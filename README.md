# Java injection (POC)

Can you load, turn on, turn off and unload Minecraft mods while the game is running, without restarting it?

I wanted a real answer for Hypixel SkyBlock mods, so I did two things. I researched what the JVM, Fabric, Forge and Mixin actually allow. Then I built a small proof of concept to see how far it goes in practice.

Short version: injecting arbitrary mods into a running client is very hard. It has been done on Fabric (see "Prior work" below), but not with a small project like this one. A small core mod that loads at startup and swaps its own modules in and out is very realistic, and that's what this repo does.

## What's here

- [`live-mod-loading-report.md`](live-mod-loading-report.md) is the research. It covers Java agents and the attach API, redefinition limits, DCEVM and the JetBrains Runtime, how Mixin behaves after startup, what breaks when a mod disappears mid-game, Hypixel's actual rules, ban risk, and the malware history around SkyBlock mods. Sources are cited, and anything I couldn't verify is marked.
- [`switchboard/`](switchboard/) is the proof of concept: a Fabric mod for Minecraft 26.2.

## How Switchboard works

The core registers its hooks with the game once, at startup: HUD, chat, tooltips, ticks, four key slots and one command. It never adds or removes a mixin later. Features live in modules that attach to those hooks. Unhooking a module is just removing its listeners, so a module can be switched off completely.

Modules can also come from outside, as separate jars. When you load one:

1. The jar is read into memory once. The exact bytes that get checked are the ones that get run.
2. It has to be signed (Ed25519) by a key you've trusted. You can also pin exact builds by hash.
3. Its bytecode is scanned first. Anything that touches processes, threads, reflection, files, the network, `System`, or Minecraft/Fabric/Mixin classes is rejected, and the reason is shown.
4. It gets its own classloader, which can only see the module API.

When you unload a module, the core checks that its classes really get garbage collected, and tells you if something was left behind.

If you join Hypixel, any module that isn't marked as allowed there gets fully unhooked. Hiding it isn't enough: Hypixel's Watchdog page says a mod that's still running can get you punished even if you aren't using it. You can't turn it back on until you leave.

A module that crashes is turned off on its own. Everything that happens is written to an append-only, hash-chained log.

## Muting mods you already have

Switchboard can also mute ordinary Fabric mods that are installed the normal way, without a restart. Every mod still loads at startup as usual. Switchboard notes everything each mod registers through Fabric API: event listeners, HUD elements and key mappings. `/sb mute <modid>` takes all of that out, and `/sb unmute <modid>` puts it back where it was.

This only goes part of the way, and Switchboard says so. A mod's mixins are applied when the game loads a class, and Switchboard's muting doesn't remove them. They can't be taken out of a loaded class in place. Removing them means rebuilding the class without them and redefining it, which Hotwire does and Switchboard doesn't. Muting also doesn't stop anything the mod set up by itself, like its own threads. So a muted mod is shown as "partly off: N mixins still active", never as off. For Hypixel this means a muted mod is still a loaded mod. If a mod isn't allowed there, take it out of the mods folder.

How much muting does depends on the mod. In the self-test:

| Mod | Removed by muting | Mixins left running |
|---|---|---|
| Kovtils 0.2.0 | 10 listeners, 2 HUD elements, 3 keys | 9 |
| Skyblocker 6.11.0 | 486 listeners, 22 HUD elements, 22 keys | 110 |
| AppleSkin 3.0.10 | 1 listener | 8 |

AppleSkin draws its overlay through mixins rather than the HUD API, so muting it changes almost nothing. That's the kind of case the report exists for.

## Prior work

Other people got further on real mods than this repo does.

- **[Hotwire](https://modrinth.com/mod/irenehotwire)** ([source](https://github.com/dearIrene/hotwire-public)) is a Fabric client mod, in beta, with about 120k downloads. It turns real Fabric mods off and on while you're in a world, and adds and updates them live. It does remove a mod's mixins: it keeps every class's original bytes, runs Mixin again without the disabled mod, and redefines the rebuilt classes. It also journals the mod's registrations and guards the mod's methods against its leftover threads. Its README reports stress tests (AppleSkin toggled 500 times, several large mods 200 times each) and lists the mods that still fail in a world. Its licence lets you read the source but not modify or redistribute it.
- **[rfmc](https://github.com/megyssstaa/rfmc)** is a Forge library that disables and re-enables mods at runtime by unregistering their event bus handlers.
- **[Toggle Mods](https://modrinth.com/mod/mod-toggle)** lets you switch Fabric mods in game, then relaunches the game to apply the change.

Hotwire does more than Switchboard. It unloads a mod fully, mixins included, and it has been tested on far more mods. If you want to switch real mods on and off, look at it first.

Switchboard looks at a narrower problem: staying within a server's rules. It mutes mods on its own when you join a server that hasn't allowed them. External modules must be signed by a key you trust, and can be pinned by hash. Every change goes into a hash-chained audit log. And it tells you plainly what is still running after a mute, instead of calling the mod off. None of this is unique to Switchboard, and it's a proof of concept, not a finished tool.

## Trying it

You need JDK 25.

```
cd switchboard
./gradlew test                    # 33 tests
./gradlew installExampleModule    # builds and signs the example module with a local dev key
./gradlew runClient
```

Then, in game:

```
/sb list
/sb enable hello
/sb disable hello
/sb reload hello     # after editing HelloModule and running installExampleModule again
/sb unload hello
```

For real mods, put their jars in `switchboard/run/mods` (Minecraft 26.x isn't obfuscated, so the normal release jars work in the dev client), then:

```
/sb mods             # every mod that can be muted, with its hook and mixin counts
/sb mute kovtils
/sb inspect kovtils  # each captured hook, and the classes its mixins change
/sb unmute kovtils
```

`./gradlew runSelftest` mutes and unmutes every mod in `run/mods`, checks the hooks go and come back in order, writes `run/switchboard-selftest.txt` and quits.

`/sb audit` shows recent log entries and checks the chain. More detail is in [`switchboard/README.md`](switchboard/README.md).

## What it doesn't do

- **Mixins:** modules can't add them, and they can't use Minecraft classes directly. Everything goes through the API. A new kind of hook means a new core version and a restart. That's the trade that makes clean unloading possible.
- **Sandboxing:** the bytecode checks make mistakes and sketchy jars obvious, but they aren't a sandbox. Java no longer has one. The signature is what you're really trusting.
- **Proof for others:** it can't prove to a server or to anyone else what your client is running. Nothing can.
- **Undoing real mods:** Switchboard's muting doesn't remove mixins. That can be done, by rebuilding and redefining the classes as Hotwire does, but Switchboard doesn't try. Muting also doesn't cover client commands or packet receivers yet. A mod unmuted mid-game has missed whatever happened while it was muted (joining a server, loading a world), so it may need a rejoin.
- **Coverage:** the module tests run outside the game, and the mute tests run inside Fabric Loader against real Fabric events. The self-test has passed in a dev client with Kovtils, Skyblocker and AppleSkin installed. I haven't checked muting by hand in a world yet, or played on a server with any of it.

## Should you use this on Hypixel?

That's your call. Hypixel's rules say modifications are used at your own risk, and anything outside their short list of allowed categories should be assumed disallowed. This project doesn't change that. The report goes through the rules in detail.

## License

MIT
