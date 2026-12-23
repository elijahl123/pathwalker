# Pathwalker

A client-side Fabric mod for Minecraft 26.4.1. Type `/goto` and your player travels to a block, mob, player or
coordinates by walking, running, jumping, swimming, climbing and, when that is quicker, digging with the best tool
you carry.

## Install

1. Use Fabric Loader 0.20.1 or newer for Minecraft 26.4.1.
2. Put Fabric API for 26.4.1 (built against 0.170.1+26.4.1) in your `mods` folder:
   https://modrinth.com/mod/fabric-api/versions
3. Put `pathwalker-mc26.4.1-1.2.0.jar` in the same folder and start the Fabric profile.

The `mods` folder is in `%appdata%\.minecraft` on Windows and `~/Library/Application Support/minecraft` on macOS.

## Commands

| Command | What it does |
| --- | --- |
| `/goto block diamond_ore` | Go to the easiest one to reach nearby, or search further out if there is none. Tags work too: `/goto block #minecraft:logs` |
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
| `/goto set path false` | Hide the route drawn on screen |
| `/goto set maxfall 3` | Longest drop onto land, 1 to 20 blocks. Above 3 will hurt |
| `/goto set range 500` | Only look for blocks and mobs within this many blocks, 16 or more |
| `/goto set range unlimited` | No limit, which is the default |

While you travel, the route is drawn in the world and shows through blocks: a blue line to follow, orange boxes around
blocks it is going to dig out, and a green box around the destination.

Settings are kept in `config/pathwalker.json`.

Opening chat or any other screen pauses the journey, and closing it carries on. The mod also stops by itself when you
are hurt and have 3 hearts or fewer.

## Finding far blocks

The loaded chunks are searched first. If the block is not there and you are in single player, the search goes on
outwards, ring by ring, until it finds one or you type `/goto stop`. Areas you have visited are read from the save, with
any changes you made. The rest is generated from the world's seed by the game itself, so ores, trees and structures are
where they will really be. You stand still meanwhile, and the distance reached is shown above the hotbar.

Generating land keeps the processor busy and adds it to the world save, as if you had explored it. A block that does not
exist in this dimension is searched for until you stop it.

## Limits

- It never places blocks, so it cannot bridge gaps wider than one block or pillar up.
- It plans through loaded chunks. A longer trip is made in stages, so it can meet a dead end that it could not see.
- Mobs and players are only found while the game shows them to you, which for most is 100 to 160 blocks or less.
- On a server, blocks are only found in loaded chunks, because the server does not tell anyone its seed.
- It avoids lava, fire and similar, and comes up for air, but it does not fight or run from mobs or eat.
- It opens wooden doors and gates. It does not use iron doors, trapdoors, boats or elytra.
- Many multiplayer servers ban automatic movement. Check the rules before using it on one.

## Build and test

Needs Java 25.

- `./gradlew build` builds the jar into `build/libs` and runs the path search tests.
- `./gradlew runClientGameTest` plays the scenarios in a real client. Add `-Pscenario=ladder` to run only some.
