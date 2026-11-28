# Switchboard (proof of concept)

Switchboard is a Fabric 26.2 client mod that turns features on and off, and loads and unloads them, without restarting the game. It's built on the "fixed hooks, dynamic modules" design from the live-mod-loading report:

- The **core** sets up every game hook once, at startup: one HUD element, one chat callback, one tooltip callback, one tick callback, four key slots and one command. It never adds or removes a mixin after launch.
- **Modules** never register anything with the game directly. They attach to the core's `HookBus`, which can remove all of a module's listeners at once.
- **External modules** are plain jars built only against `api/`. Each one gets its own classloader. That classloader can see the API and part of the JDK, and nothing else: no Minecraft, Fabric, Mixin or other mods.

## Layout

| Path | What |
|---|---|
| `api/` | The module API (`SwitchboardModule`, `ModuleContext`, the listener types). The only classes a module can see. It ships inside the core jar. |
| `src/main/java/.../core` | `ModuleManager` (loading, enabling, unloading, server policy, leak check), `HookBus`, `ModuleClassLoader`, `ModuleJar` |
| `src/main/java/.../security` | Ed25519 signatures, `TrustStore` (trusted keys plus an optional hash allowlist), `CodePolicy` and `BytecodeScanner`, `SignTool` |
| `src/main/java/.../audit` | Hash-chained `audit.log` |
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

## Commands (`/switchboard`, or `/sb`)

`list` · `enable <id>` · `disable <id>` · `load <file.jar>` · `unload <id>` · `reload <id>` · `rescan` · `gc` · `audit`

Changes are queued and applied at the end of the client tick, never mid-frame.

## Dev workflow

```
JAVA_HOME=~/.jdks/jdk-25
./gradlew test                    # 26 tests: trust, code policy, server policy, crash isolation, audit, 100x load/unload leak check
./gradlew installExampleModule    # makes dev-keys/ once, signs the example jar, installs it into run/config/switchboard
./gradlew runClient               # then /sb enable hello, edit HelloModule, installExampleModule again, /sb reload hello
```

For real use, sign with your own key using `SignTool` (`keygen`, `sign`, `hash`), and add only your public key to `trusted-keys.txt`.

## Limits (by design)

- Modules can't add mixins or touch Minecraft types. A new kind of hook means a new core release and a restart.
- The code policy narrows what a module can reach. It isn't a sandbox: Java has no in-process security boundary any more, so trust comes from the signature.
- The audit chain catches careless edits, but not someone who rewrites the whole file.
