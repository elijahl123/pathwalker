# Pathwalker

A client-side Fabric mod for Minecraft 26.4.1. Type `/goto` and your player travels to a block, mob, player or
coordinates by walking, running, jumping, swimming, climbing and, when that is quicker, digging with the best tool
you carry.

## Install

1. Use Fabric Loader 0.20.1 or newer for Minecraft 26.4.1.
2. Put Fabric API for 26.4.1 (built against 0.170.1+26.4.1) in your `mods` folder:
   https://modrinth.com/mod/fabric-api/versions
3. Put `pathwalker-mc26.4.1-1.0.0.jar` in the same folder and start the Fabric profile.

The `mods` folder is in `%appdata%\.minecraft` on Windows and `~/Library/Application Support/minecraft` on macOS.

## Commands

| Command | What it does |
| --- | --- |
| `/goto block diamond_ore` | Go to the easiest one to reach nearby. Tags work too: `/goto block #minecraft:logs` |
| `/goto mob cow` | Go to the nearest one, following it if it moves |
| `/goto player Name` | Go to a player |
| `/goto pos 100 64 -20` | Go to exact coordinates. `~` works |
| `/goto xz 100 -20` | Go to a column at any height |
| `/goto stop` | Take back control |
| `/goto protect add oak_planks` | Never break this block. Tags work too |
| `/goto protect remove oak_planks` | Allow it again |
| `/goto protect list`, `/goto protect clear` | Show or empty the list |
| `/goto set breaking false` | Turn digging off completely |
| `/goto set containers false` | Allow breaking chests, furnaces, beds and similar (protected by default) |
| `/goto set sprint false` | Walk only |
| `/goto set maxfall 3` | Longest drop onto land, 1 to 20 blocks. Above 3 will hurt |
| `/goto set range 128` | How far to look for blocks and mobs, 16 to 512 blocks |

Settings are kept in `config/pathwalker.json`.

Opening chat or any other screen pauses the journey, and closing it carries on. The mod also stops by itself when you
are hurt and have 3 hearts or fewer.

## Limits

- It never places blocks, so it cannot bridge gaps wider than one block or pillar up.
- It only knows about chunks that are loaded. For far coordinates it walks towards them in stages.
- It avoids lava, fire and similar, and comes up for air, but it does not fight or run from mobs or eat.
- It opens wooden doors and gates. It does not use iron doors, trapdoors, boats or elytra.
- Many multiplayer servers ban automatic movement. Check the rules before using it on one.

## Build and test

Needs Java 25.

- `./gradlew build` builds the jar into `build/libs` and runs the path search tests.
- `./gradlew runClientGameTest` plays the scenarios in a real client. Add `-Pscenario=ladder` to run only some.
