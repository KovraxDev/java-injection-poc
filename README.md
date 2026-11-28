# Java injection (POC)

Can you load, turn on, turn off and unload Minecraft mods while the game is running, without restarting it?

I wanted a real answer for Hypixel SkyBlock mods, so I did two things. I researched what the JVM, Fabric, Forge and Mixin actually allow. Then I built a small proof of concept to see how far it goes in practice.

Short version: injecting arbitrary mods into a running client isn't realistic. A small core mod that loads at startup and swaps its own modules in and out is very realistic, and that's what this repo does.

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

## Trying it

You need JDK 25.

```
cd switchboard
./gradlew test                    # 26 tests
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

`/sb audit` shows recent log entries and checks the chain. More detail is in [`switchboard/README.md`](switchboard/README.md).

## What it doesn't do

- **Mixins:** modules can't add them, and they can't use Minecraft classes directly. Everything goes through the API. A new kind of hook means a new core version and a restart. That's the trade that makes clean unloading possible.
- **Sandboxing:** the bytecode checks make mistakes and sketchy jars obvious, but they aren't a sandbox. Java no longer has one. The signature is what you're really trusting.
- **Proof for others:** it can't prove to a server or to anyone else what your client is running. Nothing can.
- **Coverage:** the tests run the core outside the game. I've launched it in a dev client and the signed example module loads, but I haven't played on a server with it.

## Should you use this on Hypixel?

That's your call. Hypixel's rules say modifications are used at your own risk, and anything outside their short list of allowed categories should be assumed disallowed. This project doesn't change that. The report goes through the rules in detail.

## License

MIT
