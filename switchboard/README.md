# Switchboard (proof of concept)

Switchboard is a Fabric 26.2 client mod that turns features on and off, and loads and unloads them, without restarting the game. It's built on the "fixed hooks, dynamic modules" design from the live-mod-loading report:

- The **core** sets up every game hook once, at startup: one HUD element, one chat callback, one tooltip callback, one tick callback, four key slots and one command. It never adds or removes a mixin after launch.
- **Modules** never register anything with the game directly. They attach to the core's `HookBus`, which can remove all of a module's listeners at once.
- **Real mods** (ordinary Fabric mods in the mods folder) can be muted and unmuted in game. See "Muting real mods" below.
- **External modules** are plain jars built only against `api/`. Each one gets its own classloader. That classloader can see the API and part of the JDK, and nothing else: no Minecraft, Fabric, Mixin or other mods.

## Layout

| Path | What |
|---|---|
| `api/` | The module API (`SwitchboardModule`, `ModuleContext`, the listener types). The only classes a module can see. It ships inside the core jar. |
| `src/main/java/.../core` | `ModuleManager` (loading, enabling, unloading, server policy, leak check), `HookBus`, `ModuleClassLoader`, `ModuleJar` |
| `src/main/java/.../security` | Ed25519 signatures, `TrustStore` (trusted keys plus an optional hash allowlist), `CodePolicy` and `BytecodeScanner`, `SignTool` |
| `src/main/java/.../audit` | Hash-chained `audit.log` |
| `src/main/java/.../realmods` | Muting installed mods: `Owners`, `EventLedger`, `HudLedger`, `KeyLedger`, `MixinCensus`, `RealMods`, `SelfTest` |
| `src/main/java/.../mixin` | The mixins those need, on Fabric API's event, HUD and key classes and on `KeyMapping` |
| `src/main/java/.../builtin` | Demo modules: `clock`, `watchdog-filter`, `policy-demo` |
| `example-module/` | External module `hello`, built as its own jar |

## How a jar gets loaded

1. Read the whole jar into memory, with size and entry limits. The bytes that get checked are the same bytes that get defined, so swapping the file on disk afterwards changes nothing.
2. `<jar>.sig` must be an Ed25519 signature from a key in `config/switchboard/trusted-keys.txt`.
3. If `allowlist.txt` lists any hashes, the jar's SHA-256 must be one of them.
4. Parse the manifest (`switchboard-module.properties`).
5. Scan the bytecode. Any reference outside `CodePolicy` rejects the whole jar, with a reason. Rejected: `System`, `Thread`, `ProcessBuilder`, reflection, `java.io` and `java.nio`, `java.net`, executors, and any Minecraft, Fabric or Mixin class.
6. Define the classes in a dedicated `ModuleClassLoader`. No module code runs until the module is enabled.

Every step is written to `audit.log`.

**Unloading** removes all of the module's hooks, closes its context and drops the loader. The core then forces a garbage collection and reports either "unloaded cleanly" or "left something behind; restart".

**Server policy:** on joining `*.hypixel.net` or `*.hypixel.io`, any module whose manifest doesn't include `allowedOn=hypixel` is fully disabled (its hooks are removed). You can't turn it back on until you leave, and it comes back on automatically when you do.

**Crash isolation:** if a module throws, it's switched off at the next safe point, and the frame or tick carries on for every other module.

## Muting real mods

Mods load at startup as normal. Switchboard watches what each one registers, and can take it back out later.

**Who owns a hook.** Each listener's class is traced to a mod through its code source (the jar or folder it came from), which Fabric Loader maps to a mod id. Lambdas are hidden classes, so their nest host is used. If that doesn't match, Switchboard looks for the class file in each mod's files. When the class belongs to the JDK or the game, it uses the first mod on the call stack instead. A mod bundled inside another mod's jar counts as the outer mod. The game, Fabric Loader, Fabric API, Fabric Language Kotlin and Switchboard are never muted.

**Events.** Every Fabric event is an `ArrayBackedEvent`. A mixin on its `register` keeps a list of every registration and its owner on the event itself, so short-lived events (Fabric makes new ones for each screen) are garbage collected along with it. Muting rebuilds each phase from that list in registration order, leaves out muted owners, then rebuilds the invoker under the event's lock. Unmuting does the same thing, so listeners go back exactly where they were. If a muted mod registers something new (screen events get registered on every screen open), it's recorded and held back.

**HUD.** Elements added through `HudElementRegistry` are wrapped in a gate that checks the mute set every frame. If a mod replaced another element, the original shows while that mod is muted. Removals of elements are counted, but muting can't undo them.

**Keys.** Keys registered through `KeyMappingHelper` stay in Controls with their bindings, but `isDown` and `consumeClick` return false while their mod is muted. Presses made while muted are dropped, not saved up. Mods that read the keyboard directly aren't covered.

**What stays running.** Mixins, and anything the mod set up without Fabric API. Switchboard doesn't remove mixins. Removing them means rebuilding each target class without them and redefining it, which [Hotwire](https://github.com/dearIrene/hotwire-public) does and Switchboard doesn't attempt. `MixinCensus` reads the mixin configs listed in the mod's `fabric.mod.json` (and in any mods nested inside it) and counts the mixins and the classes they target. `/sb mods` shows each muted mod as `partly off: 14 events, 2 HUD, 3 keys removed; 9 mixins still active`. A plugin can skip some declared mixins at load time, so this count is what the mod asked for, not a live reading.

**Timing and state.** Saved mutes are applied at `CLIENT_STARTED`. By then each mod's initialiser has already run, and anything it did during startup has happened. Commands are queued and applied at the end of the tick. The player's mutes are saved as `mutedMods` in `state.properties`, next to `enabled`. Each change is written to `audit.log`. A mod unmuted while you're in a world missed whatever happened while it was muted, so Switchboard tells you to rejoin if it misbehaves.

**Server policy.** `config/switchboard/real-mods.properties` lists which mods may stay unmuted on which servers, for example `kovtils=hypixel`. When you join a tagged server, every mod that isn't listed is muted. This runs in an early phase of the join event, ahead of listeners in the default phase. The notice says how many mixins are still active, because on Hypixel a muted mod is still a loaded mod. Policy mutes aren't saved, and they lift when you leave.

**Not covered yet:** client commands and packet receivers. Command registration is itself an event, so a mod that's muted when you join shouldn't get its commands for that session. Commands it already registered keep working, though. I haven't tested this yet.

## Commands (`/switchboard`, or `/sb`)

`list` · `enable <id>` · `disable <id>` · `load <file.jar>` · `unload <id>` · `reload <id>` · `rescan` · `gc` · `audit`

Real mods: `mods` · `mute <modid>` · `unmute <modid>` · `inspect <modid>` (every captured hook by kind, plus the mixin configs and target classes)

Changes are queued and applied at the end of the client tick, never mid-frame.

## Dev workflow

```
JAVA_HOME=~/.jdks/jdk-25
./gradlew test                    # 33 tests: trust, code policy, server policy, crash isolation, audit, 100x load/unload leak check, and the event ledger on real Fabric events
./gradlew runSelftest             # mutes and unmutes every mod in run/mods, checks hooks and order, writes run/switchboard-selftest.txt, quits
./gradlew installExampleModule    # makes dev-keys/ once, signs the example jar, installs it into run/config/switchboard
./gradlew runClient               # then /sb enable hello, edit HelloModule, installExampleModule again, /sb reload hello
```

Tests run inside Fabric Loader (`fabric-loader-junit`), so Switchboard's mixins apply to Fabric API in tests too. If Fabric API changes the internals they rely on, `EventLedgerTest.mixinIsApplied` fails, and every injection uses `require = 1`, so the game won't start with one missing. They were checked against fabric-api-base 2.0.4, fabric-rendering-v1 25.3.3 and fabric-key-mapping-api-v1 2.0.5 (Fabric API 0.161.0+26.2).

Dev runs use Fabric Loader 0.19.5, because Fabric Language Kotlin 1.14.2 needs it. Switchboard itself asks for 0.19.3 or later.

For real use, sign with your own key using `SignTool` (`keygen`, `sign`, `hash`), and add only your public key to `trusted-keys.txt`.

## Limits (by design)

- Muting a real mod doesn't remove its mixins, so it's never the same as uninstalling it. Removing them is possible (Hotwire rebuilds and redefines the classes), but it's out of scope here.
- Modules can't add mixins or touch Minecraft types. A new kind of hook means a new core release and a restart.
- The code policy narrows what a module can reach. It isn't a sandbox: Java has no in-process security boundary any more, so trust comes from the signature.
- The audit chain catches careless edits, but not someone who rewrites the whole file.
