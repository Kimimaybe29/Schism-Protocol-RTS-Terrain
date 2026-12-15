# Schismata's Baritone Fabric fork

This is a modification of [cabaletta/baritone v1.20.0](https://github.com/cabaletta/baritone/releases/tag/v1.20.0), specifically Git commit `25111daedf1d59e6a8dfb5a3e61885cdb8d953df`, the official Minecraft 26.3 release. The patch in this directory and that exact upstream source together give the corresponding modified source. Current local source fork ref: `69d21ac293668b8222a2e30856decc3fc845a139`.

Baritone and the modifications to its code retain the upstream LGPL v3 or later license stated in the source headers; see [the unmodified upstream license text](LICENSE-Baritone-LGPL-3.0.txt). Schismata links to a separate, replaceable Fabric JAR and does not repackage Baritone into the Tandem JAR. Preserve the fork source patch, attribution, and separate JAR when distributing this pair. Neither the upstream commercial identities nor their services are part of this project.

## Build and install (Windows)

1. Install JDK 25 and Git. From the Schismata root:
   ```powershell
   $env:JAVA_HOME = 'C:\Program Files\Zulu\zulu-25'
   .\baritone-fork\build.ps1
   .\gradlew.bat :fabric:build
   ```
   The first command clones the pinned official source into an adjacent checkout, checks the full tag commit, applies the included patch, and runs upstream's `:fabric:remapJar -Pavailable_loaders=fabric`. It explicitly verifies that the result contains the added session API. This may fetch build dependencies on its first run. It never downloads or substitutes a prebuilt Baritone JAR. Use `-Checkout` to name a different local clone.
2. For Fabric 26.3 install the generated `libs/baritone-schismata-fabric.jar` **and** the Schismata/Tandem Fabric JAR in the same instance. Also install the Minecraft 26.3 Fabric API. Remove the stock Baritone JAR from that test instance if present: the fork intentionally preserves Fabric mod ID `baritone`. This ground-only edition does not bundle or initialize the optional native Nether flight pathfinder. An upstream Baritone release does not provide the additional session API.

## Session boundaries

- Each navigation order uses the actual forked Baritone A* and movement executor with its own goal, per-instance path executor and real background `LocalPlayer` / `ClientLevel`. The underlying Minecraft instance is still the single Tandem desktop client. Chunk sampling uses that player's already loaded sections. Stock packet/chunk/render callbacks and the primary disk world cache are disabled before provider initialization; vanilla/Tandem still receive their normal packets.
- The fork runs a managed Baritone only inside Tandem's scoped background tick. Its result is a per-session movement lease via SchismRuntime. It never installs Baritone's normal `PlayerMovementInput` or writes physical keyboard keys. Foreground takeover, identity/world change or a disconnected session cancels and clears the lease.
- Schismata's navigation mode does not trigger incidental block breaking, placement, item use, inventory management, Elytra or server disconnect at arrival. A path needing such an interaction may fail. Explicit separately authorized mining, when present, belongs to Schismata's own order mechanism rather than a movement side effect.
- This fork starts in session-driven mode; it never eagerly initializes primary Baritone, and does not support ordinary stock Baritone chat/event automation as a parallel control path. On actual client shutdown the adapter releases every lease, cancels owned jobs and interrupts the daemon planner pool. This is Fabric-only validation, not a claim of NeoForge support or full compatibility with arbitrary third-party mods.

## Verified Fabric smoke

The Java-only fork `1.20.0-3-g69d21ac` built and ran in one Minecraft 26.3 client with two real background sessions and one selected observer. The observer saw both routes arrive; the local fixture also verified their positions and separately queued mining on the server. Manual takeover paused one route and returning to the observer resumed the queue. The actual client completed and exited normally with zero primary cache-open, cache-save or packer-thread warnings in this run. These results cover the local fixture, not arbitrary servers or modpacks.
