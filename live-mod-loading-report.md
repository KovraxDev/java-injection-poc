# Live mod loading in a running Minecraft Java client
### Feasibility, risks and a proof-of-concept architecture, for Hypixel SkyBlock mods on Forge 1.8.9, modern Fabric and NeoForge

*Research date: 28 November 2026. Numbers in square brackets such as [3] point to the reading list at the end.*

> **Correction, 28 November 2026.** The first version of this report said applied mixins can't be removed or undone. That was wrong. They can't be removed in place, but a class can be rebuilt from its original bytes without them and redefined. Hotwire [19], a Fabric mod I hadn't found when I wrote this, does exactly that, and it switches real mods off and on inside a world. The TL;DR, §1.1, §1.4, §1.5, §2, §3, §6 and §8 are corrected, and Hotwire, rfmc [20] and Toggle Mods [21] are added as precedent. Facts about Hotwire come from its own README, DEVELOPERS.md, licence file and Modrinth page. I haven't run it.

**Confidence tags**
- **[V]**: verified against a primary source during this research.
- **[S]**: secondary source (third-party docs, news, security vendors).
- **[K]**: well-established platform behaviour taken from background knowledge. I didn't re-fetch a source for it, so check before you depend on it.
- **[?]**: speculative or unverified.

---

## 0. TL;DR

1. **Hot-loading arbitrary third-party mods into a running client is very hard, but it has been done on Fabric.** Both Fabric and Forge do their transformation work (Mixin, coremods/ASM) while classes load. The JVM won't let you add fields or methods to classes that are already loaded unless you run a non-standard JVM [1][3]. Registries are frozen after startup [8][9], and mods hold state the loader can't see. Hotwire [19] works around the class limits by rebuilding classes and moving new members into helper classes, and it still lists mods that fail in a world. For a small project it isn't realistic.
2. **A small core mod that loads at startup and owns its toggleable modules is feasible, and it's what the ecosystem already does.** SkyHanni, Skytils, Odin, Lunar/Badlion feature toggles and ChatTriggers modules all work this way [11]. All bytecode hooks get installed once at startup. Modules are plain code that subscribes to the core's hooks and can be enabled, disabled, or even loaded and unloaded through child classloaders.
3. **Don't use external injection (the attach API) for end users.** It works on Java 8 and Java 21 to 25, but JDK 21+ prints a warning for every dynamically loaded agent and plans to deny it by default [2]. It can only change method bodies [1], and it uses the same technique that cheat injectors and malware use. Hypixel's Watchdog is server-side only and doesn't scan your files [14], so the injector itself probably isn't what gets you banned. Your mod's behaviour and packets are, and an injector makes it much harder to show other people, and yourself, what's actually running.
4. **On Hypixel, disabling a feature isn't enough. It has to be unhooked.** Hypixel says a mod that's still running can get you punished even if you aren't using its features [14]. A "disable on join" policy therefore has to remove listeners and neutralise hooks, not just hide the UI.
5. **The hardest problems** are unloading cleanly (classloader leaks), mixins that can't be removed in place (a class can be rebuilt without them and redefined, as Hotwire shows, but that's hard and has limits), interactions with other mods' state, and proving to someone else what's loaded when you can't attest the client.

---

## 1. Technical approaches to runtime injection and hot-loading

### 1.1 Java agents: `java.lang.instrument` and the Attach API

**How it works.** An agent jar can be loaded at startup with `-javaagent:` (it gets `premain`). It can also be loaded into a JVM that's already running through the Attach API (`VirtualMachine.attach(pid).loadAgent(...)`, which calls `agentmain`). Either way the agent receives an `Instrumentation` instance. With it you can register `ClassFileTransformer`s, which see every class loaded from then on, and call `redefineClasses` or `retransformClasses` on classes that are already loaded [1][K].

**Limits on redefinition.** The `Instrumentation` Javadoc says a redefinition *"must not add, remove or rename fields or methods, change the signatures of methods, or change inheritance"*. The same rule applies to retransformation [1] **[V]**. Newer JDKs moved the wording into the JVMTI spec, and only a JVM with `can_redefine_any_class` plus the unrestricted capability may go further. HotSpot never shipped that capability: JEP 159 "Enhanced Class Redefinition" exists, and the related JDK issue was *withdrawn* [1] **[V]**. In practice:

- You **can** change method bodies of classes that are already loaded, such as `Minecraft`, `GuiIngame` or `MinecraftClient`.
- You **can't** add a field to `Entity` to hold your state, add an interface (Mixin's `@Implements` and duck interfaces), or add a method. Those are exactly the things Mixin needs for anything beyond a simple `@Inject`.
- Redefinition doesn't affect stack frames that are already running, and method code the JIT has already compiled has to be deoptimised **[K]**.

**Dynamic attach is going away by default.** JEP 451 (JDK 21): *"the JVM issues a warning when [an agent is loaded dynamically]"*. To load one silently you need `-XX:+EnableDynamicAgentLoading`, and a future release will deny dynamic loading by default. Agents loaded at startup with `-javaagent` aren't affected [2] **[V]**.

| Minecraft version | Java | What this means |
|---|---|---|
| 1.8.9 (Forge, LaunchWrapper) | Java 8 | No JEP 451 warning. The Attach API lives in `tools.jar`, which ships only with a JDK, not the bundled JRE **[K]**. Self-attach is allowed on 8. |
| 1.20.5–1.21.x | Java 21 | A warning on every dynamic attach. Since Java 9, a process attaching to itself also needs `-Djdk.attach.allowAttachSelf=true` **[K]**. |
| 26.1+ | **Java 25** (the official launcher now bundles a Microsoft OpenJDK 25 build) [12] **[V]** | Same as 21. The planned deny-by-default could arrive in any release from here on [2]. |

**Verdict: technically possible, but the wrong tool for a mod manager.** It's fine for debugging your own client. As a way to deliver user-facing modules it's fragile, it gets worse with each JDK, and on a stock JVM it can only apply rebuilt Mixin output through workarounds like Hotwire's sidecar classes (§1.4). Hotwire avoids the dynamic-attach warning by loading as a launcher agent from its own jar manifest [19].

### 1.2 DCEVM / JetBrains Runtime enhanced hotswap

DCEVM, which now lives inside the JetBrains Runtime (JBR), adds `-XX:+AllowEnhancedClassRedefinition`. With it a redefinition can add or remove fields and methods and change signatures. HotswapAgent adds framework-specific reload plugins on top [3][4] **[S]**. The Fabric wiki's hotswap tutorial recommends JBR 17 with the Sponge Mixin jar as a `-javaagent` for hotswapping mixins. It reports that Java 8u181 DCEVM and Java 11 DCEVM fail or freeze [5] **[V, community wiki]**. Mixin issue #592 records hotswaps hanging on JBR 17 [6] **[V]**.

**Verdict: developer-only.** It needs a non-standard JVM that you'd have to ship and swap in for the launcher's runtime, and Lunar and the official launcher choose the runtime themselves. It reloads *code*, not *mods*: nothing re-runs your initialiser, re-registers keybinds or unhooks listeners. It's excellent for your own dev loop and wrong for end users.

### 1.3 Custom classloaders

How Fabric and Forge load code:
- **Forge 1.8.9** uses LaunchWrapper's `LaunchClassLoader` with a chain of `IClassTransformer`s. Coremods register those transformers during launch, before any mod code runs [10] **[V, forum]**. Mixin on 1.8.9 (used by most SkyBlock mods through MixinBootstrap/Essential/OneConfig loaders) hooks into the same chain **[K]**.
- **Fabric** uses Knot (`KnotClassLoader`), and Mixin is integrated directly into it **[K]**. Mods are discovered once, at launch [7].
- **NeoForge** uses ModLauncher/FancyModLoader and the module layer, with mixins applied by its own transformation service **[K]**.

A *child* classloader that you create at runtime (`URLClassLoader(parent = game loader)`) can load new classes that call into Minecraft and your core's API. Those classes **won't** be transformed by Mixin or by the game loader's transformers. That's fine as long as module code never needs to be mixed into. They also **can't** change game classes. You unload by dropping every reference to the loader and its classes and calling `close()`, then waiting for the GC **[K]**.

**Verdict: feasible, and the practical basis of a proof of concept** (see §5). The main risk is leaks (§2.8).

### 1.4 Mixin after startup

- Mixin applies changes as a target class passes through the classloader. Its wiki says mixins are pushed through the transformer chain like ordinary classes, so they must be registered *before the target loads* [13] **[V]**.
- If a target has already been loaded, Mixin refuses with `MixinTargetAlreadyLoadedException` / `IllegalClassLoadError`. Fabric API issue #5287 shows a real case [13] **[V]**.
- **Hotswap exception (dev only).** With Mixin's agent attached (`-javaagent:sponge-mixin.jar`, and in some setups `-Dmixin.hotSwap=true`), editing a mixin that *already exists* causes Mixin to re-apply it to its targets by retransformation. It's still bound by the JVM limits in §1.1 unless you run DCEVM [5] **[V wiki / S forum]**. **New** mixin configs can't be added this way, and existing ones can't be cleanly removed *by the hotswap path*.
- **Rebuild and redefine.** An applied mixin can't be stripped out of a loaded class in place. It can be undone another way: keep the original bytes of every class, run Mixin again on them without the mod you want gone, and redefine the loaded class with the result. Hotwire [19] does this on Fabric, using a separate copy of Mixin in its own classloader **[V: Hotwire README; not tested here]**. On a stock JVM the redefinition rules in §1.1 still apply, so new methods go into hidden nestmate "sidecar" classes and new fields into per-object holders, with call sites rewritten through `invokedynamic`. On the JetBrains Runtime the rebuilt class can go in whole **[V: Hotwire README and DEVELOPERS.md]**. Hotwire's own test table lists mods that still fault in a world, so this works for many mods, not all.
- **Third-party hacks.** *MixinRuntime* patches Mixin's internal processor and class tracker to allow late application [13] **[S, described via DeepWiki]**. *AsmFabricLoader* advertises an API to "unload Mixin classes" [7] **[S/?]**. Both depend on Mixin internals that change between versions and are unlikely to survive other mods' mixins on the same target.

**Verdict:** for a small project, treat Mixin as **apply once at startup**. Everything toggleable has to sit *behind* a mixin that checks a flag, never *be* the mixin. Removing a mixin later is possible by rebuilding and redefining the class, but it's a large piece of work with its own failure cases. Study Hotwire before trying it.

### 1.5 Projects that already do partial hot-reloading

| Project | What it does | Status / caveats |
|---|---|---|
| **ChatTriggers (CT.js)**, 1.8.9 Forge; ctjs 3.x for modern Fabric | JavaScript modules on a Rhino fork, loaded, unloaded and reloaded in-game (`/ct load`, `/ct unload`, `/ct reload`). It's the most widely used SkyBlock precedent [11] **[S]** | It reloads *scripts*, not jars. Scripts can only use CT's API plus Java reflection. Hypixel treats CT modules like any other mod. |
| **Hotwire** (Fabric, client-side, in beta; MC 1.21.x and 26.x) [19] | Switches real Fabric mods off and on while the game runs, inside a world, and adds and updates them live. It removes a mod's mixins by rebuilding classes from their original bytes without that mod and redefining them (§1.4). It loads itself as an agent through `Launcher-Agent-Class` in its jar manifest. It journals registrations (event listeners, key binds, packet handlers, HUD layers) and inserts a "tripwire" check at the top of the mod's methods, because it can't simply stop the mod's threads. Stress tests in its README: AppleSkin toggled 500 times, and SkyHanni, Xaero's Minimap, Simple Voice Chat and Essential 200 times each **[V: Hotwire README and Modrinth page; not tested here]** | About 120k downloads on Modrinth. Its test table lists in-world faults (for example Distant Horizons when turned off, Chatting when turned on) and mods it refuses. Some switches save and reopen the world first. It doesn't undo side effects such as files written or natives loaded, and it never switches a fixed list of mods (Fabric API, Sodium, Lithium and others). Licence: PolyForm Strict 1.0.0 with extra terms, so the source is readable but not modifiable or redistributable, apart from the unmodified jar in modpacks **[V: LICENSE.md, my summary, not legal advice]** |
| **rfmc** (Forge) [20] | A library you copy into a Forge mod. It disables and re-enables other mods at runtime by setting their state and unregistering, then re-registering, their `MinecraftForge.EVENT_BUS` handlers, using reflection **[V: rfmc README]** | Its README targets Forge 1.8.9. I couldn't confirm NeoForge support **[?]**. It says nothing about mixins or other hooks, so they presumably keep running. |
| **Toggle Mods** (Fabric, client-side) [21] | An in-game menu for switching mods on and off | Changes take effect through "Apply & Relaunch", which restarts the game **[V: Modrinth page]**. It's a mod manager, not live unloading. |
| **Muto** (Fabric, MC 26.3, Java 25) | Claims add, remove and reload of Fabric mods **from the title screen**. It unfreezes `MappedRegistry` during the reload pass, refuses to reload in a world, and rolls back on failure [7] **[S/?, only the project's own listing]** | Unverified. The fact that it won't reload in-world says something on its own. |
| **AsmFabricLoader** | Alternative Fabric loader features, including Mixin "unloading" [7] | **[?]** I didn't test it. |
| **Weave Loader** (Lunar Client 1.8.9 and later) | Mod loader delivered as a **startup `-javaagent`**, launched through Weave-Manager or LCQT [15] **[S]** | It's a *startup* agent, not a live one. Shows that agents are the accepted way into Lunar. |
| **Fabric/Forge dev hotswap** (Loom/ForgeGradle + JBR) | Edits to method bodies and mixins while debugging [4][5] | Dev only. |
| **Core-plus-modules mods** (SkyHanni, Skytils, Odin, NEU, OneConfig-based mods) | Hundreds of features toggled live from a config GUI | The proven pattern. All code is shipped and hooked at startup. |

### Why none of this is mainstream (synthesis)
1. Both loaders are built around *transform at class load* (Mixin, coremods). Undoing that after the fact means keeping original class bytes, re-running the transformers and redefining classes within the JVM's limits [1][13]. Hotwire shows it can be done [19], but it takes a lot of machinery and still fails for some mods.
2. Registries are synced to servers and frozen after startup [8][9].
3. The ecosystem has no unload lifecycle. Fabric's documented `Event` API has `register()` and no unregister [16] **[V: none documented]**. Forge's bus has `unregister` [10], but mods never expect it to be called.
4. A restart takes 20 to 60 seconds. For most people that cost is smaller than the debugging cost of a half-unloaded mod.
5. Anyone who wants live toggling already gets it *inside* one mod, which settles the demand without loader support.

---

## 2. What breaks when you add or remove a mod mid-game

| Subsystem | What goes wrong | Live toggle? |
|---|---|---|
| **Registries** (blocks, items, entities, sounds, particles) | Fabric and vanilla freeze built-in registries after bootstrap. NeoForge/Forge fire `RegisterEvent` once and then freeze, and IDs are synced with servers [8][9] **[V]**. Adding entries late breaks syncing, saved data, and references other mods cached. Removing entries leaves dangling `Item` objects in inventories and caches. | **Restart.** Client-only SkyBlock mods rarely register content, so this usually doesn't apply to them. |
| **Mixins / coremod ASM** | They can't be applied after the target class loads by normal means, and they can't be removed in place [13]. The class can be rebuilt without them and redefined, as Hotwire does [19]. That's hard, bound by the JVM's redefinition rules unless you're on the JetBrains Runtime, and Hotwire's own results include failures. | **Restart** for the hook itself, unless you take on Hotwire-style rebuilding. A toggle *behind* a hook is fine. |
| **Event bus subscriptions** | Fabric: no documented unregister [16], so a core needs its own dispatcher that supports removal. Forge 1.8.9: `MinecraftForge.EVENT_BUS.unregister(obj)` works if you pass the same instance [10] **[V, forum]**. | **Safe**, if the core owns dispatch. |
| **Rendering hooks** (HUD, world render, GUI overlays) | Usually event-driven. Risk comes from GL state left dirty mid-frame, cached VBOs, textures and framebuffers not released, and shaders compiled for removed modules. | **Safe** with an `onDisable` that frees resources on the render thread. |
| **Keybinds** | Vanilla builds the key list when `GameSettings`/`Options` is created, and saves bindings in `options.txt`. Fabric's `KeyBindingHelper` expects registration during init. On 1.8.9, binds are appended to the `keyBindings` array, so late adds technically work but break the Controls screen and saved values **[K]**. | **Hybrid.** Register a fixed pool of keybinds in the core at startup and let modules claim them, or have the core handle keys itself. |
| **Commands** | Client commands (Fabric `ClientCommandRegistrationCallback`, Forge 1.8.9 `ClientCommandHandler`) are built at startup or join. Brigadier trees can be rebuilt on join **[K]**. | Mostly safe through a single core command (`/kov module …`). |
| **Config** | Fine if each module owns its own file and the core serialises access. Breaks if two module versions share a schema. | **Safe.** |
| **Resource packs / assets** | Adding a resource pack calls for a resource reload (F3+T). That's slow but supported **[K]**. Module textures in a dynamic classloader need a custom resource pack provider or must be loaded as `DynamicTexture`s. | **Safe with a reload hitch.** |
| **Networking / packets** | Custom payload channels are registered and announced on join. Modules that read or modify packets are exactly what Hypixel prohibits anyway [14]. | **Avoid.** |
| **Threads, executors, sockets, schedulers** | Leaks if `onDisable` doesn't stop them, and that's the main way unload ends up incomplete. | Safe only if the core owns the scheduler. |
| **State held by other mods** | Other mods may cache your classes (reflection, `Class.forName`, hard dependencies), and Mod Menu/OneConfig list your config screens. Some mods use your API. The loader can't see or clean any of this. | **Restart** for anything another mod depends on. |
| **Static singletons / companion objects** | Survive disable. Survive unload too, if anything references them. | Design rule: no statics in modules. |

### 2.8 The unload problem
A child classloader is collected only when *nothing* refers to it. That includes a listener left in a Fabric `Event`, a `ThreadLocal`, a running thread whose context classloader is yours, a cached lambda, an entry in a `ConcurrentHashMap` inside Minecraft, a Gson `TypeAdapter`, a `java.util.logging` handler, and a resource bundle or `ServiceLoader` cache **[K]**. This is the same problem servlet containers have dealt with for 20 years, and they still leak. A proof of concept has to *test* for unload. Hold a `WeakReference` to the loader, call `System.gc()`, and confirm it's cleared.

### 2.9 Safe vs restart: practical classification
- **Safe to toggle live** (with a core that owns hooks): HUD overlays and text displays, chat filters, chat formatting and copy tools, waypoints/beacon *rendering* of data you already have, sound and visual tweaks, inventory tooltips (price and lore info), timers and reminders, screenshot and clipboard helpers, cosmetic render changes, config GUIs, API-backed lookups (bazaar, AH, profile viewers).
- **Restart realistically required:** anything needing a *new* mixin, coremod or ASM change; new registry content; new packet channels; changes to the core itself; mods other mods depend on; rendering pipeline replacements (Sodium/Iris/OptiFine-type); anything that changes `options.txt` structure.

---

## 3. Precedent and discussion

- **Dev-environment hotswap** is documented and supported by Fabric (wiki moving to docs.fabricmc.net, "Launching the game: hotswapping classes / mixins") [5] and by the Forge community wiki "Hotswap" page [4]. Its limits are the ones in §1.2.
- **Fabric Loader** offers no API for adding or removing mods after launch. The loader docs describe discovery and launch-time entrypoints only [7] **[V: none in the docs]**. I **found no official FabricMC, Forge or NeoForge proposal** for runtime unload during this research **[?]: absence of evidence, not a definitive search of every issue tracker**.
- **Launchers and clients claiming live toggling.** Lunar Client, Badlion and Feather toggle *built-in* modules live. That's the core-plus-modules pattern with closed-source modules **[K]**. Hypixel's rules page confirms they may "forcefully disable disallowed modifications" in such clients [14] **[V]**, which shows server-driven module toggling exists.
- **Live switching of real mods.** Hotwire [19] is the strongest precedent I know of. It turns ordinary Fabric mods off and on inside a world, including their mixins, and adds and updates them live. Its README reports stress tests and lists the mods that still fail **[V: its README; not tested here]**. On Forge, rfmc [20] enables and disables mods at runtime by unregistering their `EVENT_BUS` handlers, which leaves other hooks in place. Toggle Mods [21] offers the switch in game but applies it by relaunching.
- **Scripting runtimes** (ChatTriggers) are the long-standing SkyBlock precedent for loading *third-party scripts* live [11].
- **Why it hasn't become mainstream:** see the end of §1.5.

---

## 4. Anti-cheat and server-rule failsafes

### 4.1 What Hypixel's official pages actually say (read 28 Nov 2026)

From **Hypixel Allowed Modifications** [14a] **[V]**:
- All mod use is *"at your own risk"*, including mods listed as examples. Hypixel can't review every version.
- Get mods only from their official source. Unofficial copies may include *"unadvertised features"* or malicious code.
- Four allowed categories: client performance, aesthetic (no transparency changes, no extra perspective), cosmetic HUD (*no information normally unavailable to the player*: mini-maps, other players' health and distance indicators aren't allowed), and brightness/gamma.
- **"If a modification does not fit into one of these categories, it should be assumed that it is disallowed by default."**
- Anything that **automates** gameplay is strictly disallowed (macros, auto-clickers, auto-sprint, aim assist).
- Mods that **"alter the way in which your Minecraft client interacts with and communicates with our server"** are strictly disallowed, even if they fall into an allowed category.
- Bundled clients (Lunar, Badlion) are allowed only if every included feature is allowed by itself and disallowed ones "can be fully disabled". The player is responsible.

From **Hypixel SkyBlock Rules** [14b] **[V]**: automated actions (auto-clickers, macros, *scripts*) and disallowed modifications count as abusive gameplay. Penalties can include resetting skills or profiles. "Giving away/asking players to test a mod" is listed as a common scam.

From **About the Hypixel Watchdog System** (updated about Nov 2026) [14c] **[V]**:
- Watchdog *"is entirely server side"*. It doesn't read your files.
- Bans are based on behaviour that deviates from vanilla, *"a mod … sending irregular data to the server"*, and macros or auto-clickers.
- **"If the modification is still running but you are not using its features, you are still at risk."** Having a mod on disk is fine. Having it running isn't automatically fine.
- Staff don't approve mods on request.

**Important reading of the rules.** Strictly applied, many popular SkyBlock QoL features (overlays that show information the player couldn't otherwise see, dungeon solvers, waypoints) fall outside the four allowed categories. Players use them under the "at your own risk" posture, not with permission. A live loader doesn't change that and gives you no extra cover.

### 4.2 Could a runtime injector itself get you flagged or banned?

- **By Hypixel/Watchdog: unlikely in itself**, because Watchdog is server-side and doesn't inspect the client [14c] **[V]**. Watchdog sees packets and movement, so a bug in an injected module that sends odd packets (wrong timing, clicks outside the GUI, packets out of order) is what gets flagged. Hot-swapping code mid-session *raises* the odds of those bugs, for example a module disabled halfway through a click sequence.
- **By the client you inject into:** Lunar and Badlion run their own closed clients. Injecting agents into them may break their terms, and they may have anti-tamper checks. Weave's existence shows Lunar tolerates startup agents in practice, but I couldn't confirm anything official **[?]**.
- **By antivirus/EDR:** a process that calls `VirtualMachine.attach` on another JVM and loads code from a jar it downloaded looks, from the outside, *identical* to a RAT or token stealer (see §5). Expect heuristic AV detections and, more importantly, community distrust: SkyBlock players have been trained, correctly, to treat "loader that injects into your game" as malware [17][18].
- **Server rules beyond Hypixel:** other servers run *client-side* anti-cheats or mod-list checks (Forge's mod-list handshake on 1.8.9 sends your mod IDs to the server **[K]**). A live loader that changes the active mod set mid-session makes the declared mod list stale. That looks like the evasion trick known as mod-list spoofing **[?]: depends on the server**.
- **Bottom line:** the technique isn't what's being policed. Behaviour and intent are. But a live injector removes the one easy proof you have ("this is the jar in my mods folder") and looks like the tooling cheat clients use. **Prefer startup loading plus in-process toggles.**

### 4.3 Failsafes a live loader should have

1. **Module allowlist by content hash.** Keep a manifest of `{moduleId, version, sha256, publisherKeyId, allowedOn: [hypixel.net, *], capabilities}`. Refuse anything whose hash isn't listed.
2. **Signed manifests.** Ed25519 signatures over the manifest, with publisher public keys pinned inside the core jar. JAR signing (`jarsigner`) works on Java 8 and up, but a detached signature is simpler to check and harder to strip **[K]**.
3. **Capability declarations, enforced by API surface.** Modules get a core API (render, chat-read, tooltips) and *no* access to the network handler. Without a SecurityManager (deprecated since JDK 17 and permanently disabled in JDK 24 **[K]**) you can't sandbox Java code in the same process, so this is a *review aid*, not a security boundary. Combine it with a bytecode scan at load time that rejects references to `ClientPlayNetworkHandler.sendPacket`, `NetHandlerPlayClient.addToSendQueue`, `Robot`, reflection on network classes, `Runtime.exec`, `URLClassLoader`, and so on.
4. **Disable-on-join policy.** On `ClientPlayConnectionEvents.JOIN` / Forge `ClientConnectedToServerEvent`, match the server address (`*.hypixel.net`, `*.hypixel.io`). Then **fully disable** (unregister and release) every module not tagged as allowed for that server, and block enabling them until disconnect. Because of Watchdog's "still running" warning [14c], *unhooked* has to mean the module's code really can't run.
5. **Known-cheat signatures.** Block-list hashes and class-name patterns of known macro and cheat modules and known malware families (fractureiser stage files, MaksStealer, Stargazers samples [17][18]). This is a weak control, trivially evaded by renaming or repacking, so treat it only as a tripwire.
6. **Transparency log.** Append-only local log of every load, enable, disable and unload: timestamp, module hash, server, trigger. Optionally hash-chain it so after-the-fact edits are detectable. Show the active module set on screen (F3 line or tab footer) so it shows up in recordings.
7. **No toggling mid-action.** Queue enable/disable to safe points (GUI closed, not mid-click, end of tick) so a half-finished sequence never sends odd packets.

**What none of this solves:** you can't *prove* to a third party (Hypixel, a guild, a tournament) what's running in your client. There's no remote attestation for a Java process. Signed manifests prove what the *loader* claims to allow. They don't stop a user, or malware, from patching the loader.

---

## 5. Security risks of a runtime loader, and mitigations

### 5.1 The threat landscape (SkyBlock is a prime target)
- **fractureiser (2023):** a multi-stage Java malware that infected `.jar` files and spread through mods re-uploaded to CurseForge from new accounts, with persistence on Windows and Linux [17] **[V, primary investigation repo]**.
- **Stargazers Ghost Network (2025, Check Point):** fake GitHub repos for SkyBlock-style tools ("Skyblock Extras", "Polar Client") that drop a Java stealer for Minecraft session tokens, Discord and Telegram credentials [18] **[S]**.
- **MaksStealer, WeirdUtils, WeedHack (2025):** SkyBlock-themed or general mod stealers targeting session IDs [18] **[S]**.
- Hypixel itself says unofficial downloads may contain spyware [14a], and lists "asking players to test a mod" as a scam [14b].

### 5.2 New attack surface a *live* loader adds
1. **Remote code delivery.** A loader that fetches modules is a package manager, and it inherits every supply-chain risk (account takeover, typosquats, a compromised CDN).
2. **A listening control channel.** If the loader accepts "load this jar" over a local socket, HTTP port or file-drop folder, any process on the machine, or a web page through DNS rebinding to `localhost`, can push code into a game that holds your Microsoft session token.
3. **The Attach API itself.** Any process running as the same OS user can attach to your Minecraft JVM by default and inject an agent. That's already true today and isn't unique to your loader, but a loader that *encourages* attach normalises it.
4. **Same-process code has full privileges.** Modules can read `Minecraft.getSession()` / `MinecraftClient.getSession()` (the access token), the filesystem and the network. There's no in-JVM sandbox (§4.3.3).

### 5.3 Mitigations
- **Sign and pin everything.** Ship publisher keys in the core. Verify signature *and* hash before defining a single class. Never let a module install another module.
- **No inbound control channel.** Control comes only from the in-game GUI or commands. If you need IPC, use a named pipe or Unix socket with an OS-user ACL and a per-session secret, never TCP on `0.0.0.0` or an unauthenticated `localhost`.
- **Harden the JVM you control.** If you own the launch arguments, add `-XX:+DisableAttachMechanism` (HotSpot) and `-XX:-EnableDynamicAgentLoading` so *nothing*, your own loader included, can attach later [2] **[V for the second flag; K for the first]**. That's a strong argument for the startup core-mod design.
- **Static checks before loading.** Reject modules that reference session or token classes, `Runtime.exec`/`ProcessBuilder`, raw sockets, `Unsafe`, `defineClass`, nested classloaders, or packet send methods, unless a capability allows it and a human reviewed it.
- **Reproducible builds plus a public source link per manifest entry**, so the community can audit the jars behind each hash.
- **Pin your token-handling expectations.** Tell users the recovery step Hypixel recommends (sign out of all devices on the Microsoft account to invalidate stolen sessions) [18 via Hypixel safety guide] **[S]**.

---

## 6. Feasibility verdict per approach

| Approach | Loads new code live? | Unloads? | Can add mixins live? | Works on 1.8.9 Forge | Works on modern Fabric / NeoForge | End-user viable | Verdict |
|---|---|---|---|---|---|---|---|
| External attach agent (`agentmain`) | Yes | Partially (no member changes) | No (body-only retransform) | Yes (needs JDK `tools.jar`) | Yes, with a warning on 21 to 25; future default-deny [2] | Poor | **Don't use.** Fragile, looks like malware. |
| Startup `-javaagent` (Weave-style) | Only at startup | No | n/a | Yes | Yes | OK | Fine as a *loader*. Not "live". |
| DCEVM / JBR hotswap | Redefines code only | No lifecycle | Re-applies existing mixins in dev | Poor (Java 8 DCEVM flaky) [5] | Dev only (JBR 17/21) | No | **Dev tool only.** |
| Late Mixin hacks (MixinRuntime, AsmFabricLoader) | Yes | Claimed | Claimed | ? | ? | Very risky | **Research curiosity.** Don't ship. |
| Rebuild and redefine (Hotwire) [19] | Yes (adds and updates mod jars) | Yes, including mixins (with listed failures) | Yes, by re-running Mixin and redefining. New members go to sidecars and holders, or straight in on JBR | No (Fabric only) | Fabric yes (1.21.x, 26.x). NeoForge no | In beta, about 120k downloads | **Strongest precedent.** Study it before building a full unloader. Its licence doesn't allow reusing its code. |
| Title-screen full reload (Muto-style) | Yes | Yes (claimed) | At reload | No known 1.8.9 port | Claimed on 26.3 [7] | Unproven | **Watch it, verify it yourself.** Not mid-game. |
| Scripting runtime (CT.js-style) | Yes (scripts) | Yes | No (uses host's hooks) | Yes (proven) | Yes (ctjs 3.x) | Proven | **Viable** if you accept a scripting language. |
| **Core mod plus toggleable modules** (built-in) | Toggle only | Toggle only | All hooks at startup | Yes (proven) | Yes (proven) | Proven | **Recommended baseline.** |
| **Core mod plus modules in child classloaders** | Yes (module jars) | Yes, if no leaks | No (host-provided hooks only) | Yes | Yes | Good | **Recommended proof of concept.** |

---

## 7. Recommended proof-of-concept architecture

**"Fixed hooks, dynamic modules."** A small core mod is installed normally (Fabric mod / Forge 1.8.9 mod). It installs *every* bytecode hook it will ever need at startup. Modules are plain jars loaded into child classloaders that only talk to the core's API.

```
┌──────────────────────────── Minecraft JVM (started normally) ───────────────────────────┐
│ Fabric Knot / Forge LaunchClassLoader                                                    │
│ ┌──────────────── core mod (loaded at startup) ─────────────────┐                        │
│ │ Mixins/ASM: fixed hook points → HookBus.fire(...)              │                        │
│ │ HookBus: own dispatcher with register/unregister (per module)  │                        │
│ │ ModuleManager: discover → verify(sig+hash) → scan → load       │                        │
│ │ ServerPolicy: on join, disable non-allowed modules             │                        │
│ │ KeyPool (N pre-registered binds), CommandRoot (/core …)        │                        │
│ │ ResourceProvider, Scheduler (owned threads), AuditLog          │                        │
│ └────────────────────────────────────────────────────────────────┘                        │
│     ▲ API interfaces only (core-api package, the only shared types)                      │
│ ┌───┴────────────┐  ┌────────────────┐  ┌────────────────┐                               │
│ │ ModuleLoader A │  │ ModuleLoader B │  │ ModuleLoader C │  child URLClassLoaders,        │
│ │  hud-timers    │  │  chat-filter   │  │  price-tooltip │  parent = core-api only        │
│ └────────────────┘  └────────────────┘  └────────────────┘                               │
└──────────────────────────────────────────────────────────────────────────────────────────┘
```

**Key design rules**
1. **Hooks are stable and owned by the core.** For example `onHudRender(ctx)`, `onChatReceived(msg) → Result`, `onTooltip(stack, lines)`, `onTick`, `onWorldRender(ctx)`, `onGuiOpen`, `onKey(slot)`. Each mixin does `if (HookBus.hasListeners(X)) HookBus.fire(X, …)`, which costs almost nothing when unused.
2. **No mixins in modules, ever.** If a module needs a new hook, that's a core release, and therefore a restart. This one rule avoids the hardest parts of §1.4.
3. **Lifecycle contract:** `onLoad(api)`, `onEnable()`, `onDisable()`, `onUnload()`. Everything a module registers goes through a `Registrar` the core tracks per module, so the core can force-unregister everything even if the module's `onDisable` is buggy.
4. **Classloader isolation.** The module loader's parent is a filtering loader that exposes only `core-api` plus Minecraft and the JDK. Forbid nested classloaders. On unload, the core clears its registrations, `close()`s the loader, and checks with a `WeakReference` plus GC that the loader was collected. If it wasn't, it shows *"module X leaked; restart recommended"*.
5. **Threads and resources only through the core** (`api.scheduler()`, `api.textures()`), so the core can cancel and free them.
6. **Keybinds from a fixed pool** of about 8 named slots registered at startup ("Module key 1…8"). Modules claim slots, which keeps vanilla keybind invariants intact.
7. **Policy before code:** verify signature, check the hash allowlist, run the bytecode capability scan, check the server policy, then define classes. Write an audit line at each step.
8. **Server policy defaults to deny on Hypixel:** only modules tagged `hypixel-ok` stay enabled after `JOIN`. They're re-checked on every server switch. Queue toggles to safe points.
9. **Dev loop:** use JBR plus the Mixin agent for *core* development [5]. Modules get "hot reload" for free through unload and load.

**Per-platform notes**
- **Forge 1.8.9:** LaunchWrapper plus Mixin through a tweaker (the usual SkyBlock setup). The Forge `EVENT_BUS` already supports `unregister` [10], but route everything through your own `HookBus` anyway so behaviour matches across platforms. Java 8 means no JEP 451 concerns. Beware Gson, Guava and Apache versions bundled with 1.8.9 when modules bring their own dependencies (shade or relocate them).
- **Modern Fabric (Java 21/25):** use Fabric API events *only inside the core*. Since there's no unregister [16], the core registers each event once and fans out to modules. Client commands go through one root command. Remapping: modules compiled against named mappings need to be remapped to intermediary, the same as normal mods. Ship the remapping in the module build, not at runtime.
- **NeoForge:** relevant only if you target it. Its `IEventBus` supports `unregister`, and registries are frozen after `RegisterEvent` [9]. SkyBlock mods overwhelmingly target 1.8.9 Forge or Fabric, so treat NeoForge as optional **[?: based on ecosystem observation]**.

**Milestones**
1. A core with 5 hooks plus 2 built-in modules toggled live. *Done when:* HUD and chat modules toggle with no leftover effect.
2. External module jars in child classloaders. *Done when:* load, unload and load again works 100 times with no growth in loaded classes or heap (check with `jcmd GC.class_stats` / VisualVM).
3. Signature, hash and capability scan. *Done when:* a tampered jar and a jar that references `sendPacket` are both rejected.
4. Server policy plus audit log. *Done when:* joining `hypixel.net` disables non-tagged modules in the same tick, and it's logged.
5. Optional: ctjs-style scripting on top of the same API.

---

## 8. Hardest unsolved problems

1. **Leak-free unload in a process full of other people's code.** Minecraft, Fabric API and third-party mods can cache your classes in ways you can't see (§2.8). Detecting leaks is solvable. Guaranteeing there are none isn't.
2. **Mixins can't be removed in place.** Neither Mixin nor the loaders offer a supported way to remove an applied mixin or add one late [13]. A class can be rebuilt from its original bytes without the mixin and redefined, and Hotwire [19] does this for real mods. It's hard: on a stock JVM new members need sidecar classes and holders, the mod's threads and side effects still have to be dealt with, and Hotwire's own results include mods that fault in a world.
3. **Interactions between mods.** Toggling a module changes the behaviour other mods see, and no loader models that dependency.
4. **No remote attestation.** You can't prove to a server, or to yourself after malware, which code is running. Signatures only prove what the loader *intends*.
5. **The future of the JVM.** Dynamic agents are being phased out [2] and the SecurityManager is gone **[K]**. In-process sandboxing for Java isn't coming back. Isolation would mean running modules out of process, which kills rendering hooks.
6. **Trust and perception.** In a community repeatedly hit by mod malware [17][18], "a loader that pulls code into your running game" will be met with suspicion. Being open about what you do (open source, reproducible builds, a public module index) matters as much as the technical work.

---

## 9. Reading list

**JVM**
1. Oracle, `java.lang.instrument.Instrumentation` (Java 8): https://docs.oracle.com/javase/8/docs/api/java/lang/instrument/Instrumentation.html · JDK-8245433 (spec move to JVMTI): https://bugs.openjdk.org/browse/JDK-8245433 · JEP 159 Enhanced Class Redefinition: https://openjdk.org/jeps/159 · JDK-8046149 (withdrawn): https://bugs.openjdk.org/browse/JDK-8046149
2. JEP 451, Prepare to Disallow the Dynamic Loading of Agents: https://openjdk.org/jeps/451
3. JetBrains Runtime / enhanced redefinition overview (Compose Hot Reload docs, third-party mirror): https://www.mintlify.com/JetBrains/compose-hot-reload/concepts/jetbrains-runtime · HotswapAgent with JBR (Vaadin docs): https://vaadin.com/docs/latest/configuration/live-reload/hotswap-agent
4. Forge Community Wiki, Hotswap: https://forge.gemwire.uk/wiki/Hotswap

**Mixin / loaders**
5. Fabric Wiki, Hotswapping Mixins (moving to docs.fabricmc.net "Launching the game"): https://wiki.fabricmc.net/tutorial:mixin_hotswaps
6. SpongePowered/Mixin issue #592 (hotswap hang on JBR): https://github.com/SpongePowered/Mixin/issues/592
7. Fabric Loader docs: https://docs.fabricmc.net/develop/loader/ · fabric-loader repo: https://github.com/FabricMC/fabric-loader · Muto listing (unverified claims): https://www.curseforge.com/minecraft/mc-mods/muto · AsmFabricLoader: https://awesome.ecosyste.ms/projects/github.com%2Fflorianmichael%2Fasmfabricloader
8. Forge docs, Registries: https://docs.minecraftforge.net/en/latest/concepts/registries/
9. NeoForge docs, Registries: https://docs.neoforged.net/docs/concepts/registries · NeoForge registry rework post: https://neoforged.net/news/20.2registry-rework/
10. Forge forum, unregistering handlers needs the same instance: https://forums.minecraftforge.net/topic/7750-fixed-unregistering-of-rendergameoverlayevent-does-not-work · IClassTransformer = coremod: https://forums.minecraftforge.net/topic/88470-iclasstransformer-on-1152/
11. ChatTriggers / ctjs: https://github.com/ChatTriggers/ctjs · https://modrinth.com/mod/chattriggers/changelog
12. Mojang, Minecraft 26.1 Snapshot 1 (Java 25): https://www.minecraft.net/sv-se/article/minecraft-26-1-snapshot-1 · Fabric "Installing Java": https://docs.fabricmc.net/players/installing-java/windows
13. Mixin wiki, "Flippin' Mixins, how do they work?": https://github.com/SpongePowered/Mixin/wiki/Flippin'-Mixins,-how-do-they-work%3F · Fabric API #5287 (`MixinTargetAlreadyLoadedException`): https://github.com/FabricMC/fabric-api/issues/5287 · MixinRuntime (third-party analysis): https://deepwiki.com/yiyuyan/MixinRuntime/4.1-environment-patching-transformers
16. Fabric docs, Events: https://docs.fabricmc.net/develop/events

**Hypixel (primary, read 28 Nov 2026)**
14a. Hypixel Allowed Modifications: https://support.hypixel.net/hc/en-us/articles/6472550754962-Hypixel-Allowed-Modifications
14b. Hypixel SkyBlock Rules: https://support.hypixel.net/hc/en-us/articles/4508088842898-Hypixel-SkyBlock-Rules
14c. About the Hypixel Watchdog System: https://support.hypixel.net/hc/en-us/articles/360019613300-About-the-Hypixel-Watchdog-System

**Loaders using agents**
15. Weave-MC: https://github.com/Weave-MC · Lunar Client Qt: https://github.com/Youded-byte/lunar-client-qt

**Live switching of real mods (added in the 28 Nov 2026 correction)**
19. Hotwire: https://modrinth.com/mod/irenehotwire · source, README, DEVELOPERS.md and LICENSE.md: https://github.com/dearIrene/hotwire-public
20. rfmc: https://github.com/megyssstaa/rfmc
21. Toggle Mods: https://modrinth.com/mod/mod-toggle

**Security**
17. fractureiser investigation (primary): https://github.com/fractureiser-investigation/fractureiser/ · Bitdefender analysis: https://www.bitdefender.com/blog/labs/infected-minecraft-mods-lead-to-multi-stage-multi-platform-infostealer-malware
18. Check Point, Stargazers Minecraft mod malware (2025): https://research.checkpoint.com/2025/minecraft-mod-malware-stargazers/ · MaksStealer (Gridinsoft): https://blog.gridinsoft.com/maksstealer-malware-analysis-removal/ · WeirdUtils: https://blog.mmpa.info/posts/weirdutils · Hypixel-community safety guide: https://hydocs.github.io/safety-guide

---

### Gaps in this research
- I didn't search every issue on the FabricMC, Forge and NeoForge trackers. The "no official proposal" claim (§3) is only as good as the searches I ran.
- Muto, AsmFabricLoader and MixinRuntime are described from their own listings or third-party summaries, not tested.
- Hotwire, rfmc and Toggle Mods are described from their own READMEs and listings, not tested. I missed Hotwire in the first version of this report, which is a sign the precedent search wasn't thorough.
- Lunar/Badlion anti-tamper and terms-of-service positions on agent injection weren't confirmed from primary sources.
- Facts tagged **[K]** (Java 8 `tools.jar`, `allowAttachSelf`, `DisableAttachMechanism`, SecurityManager removal, keybind internals) are standard but weren't re-cited here.
