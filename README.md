# Pathwalker

A client-side Fabric mod for Minecraft 26.4.1. Type `/goto` and your player travels to a block, mob, player or
coordinates the quickest way it can find: sprinting with jumps, leaping over gaps, swimming, climbing, landing long
falls with a water bucket and, when that is quicker, digging with the best tool you carry.

## Install

1. Use Fabric Loader 0.20.1 or newer for Minecraft 26.4.1.
2. Put Fabric API for 26.4.1 (built against 0.170.1+26.4.1) in your `mods` folder:
   https://modrinth.com/mod/fabric-api/versions
3. Put `pathwalker-mc26.4.1-1.6.0.jar` in the same folder and start the Fabric profile.

The `mods` folder is in `%appdata%\.minecraft` on Windows and `~/Library/Application Support/minecraft` on macOS.

## Commands

| Command | What it does |
| --- | --- |
| `/goto block diamond_ore` | Go to the easiest one to reach nearby, or search further out if there is none. Tags work too: `/goto block #minecraft:logs` |
| `/goto mob cow` | Go to the nearest one, following it if it moves |
| `/goto player Name` | Go to a player |
| `/goto pos 100 64 -20` | Go to exact coordinates. `~` works |
| `/goto xz 100 -20` | Go to a column at any height |
| `/goto waypoint home` | Go to a waypoint |
| `/goto stop` | Take back control, also from mining |
| `/mine diamond_ore 10` | Find and break 10 of a block and pick up the drops. Tags work too |
| `/mine diamond_ore 10 return home` | The same, then walk to the waypoint `home` |
| `/mine stop` | Take back control |
| `/craft stone_pickaxe` | Craft an item from your inventory, or list what is missing |
| `/craft ladder 9` | Craft at least 9 |
| `/craft stop` | Take back control |
| `/wp add home` | Save where you stand. Add coordinates to save another place |
| `/wp protect home 20` | Break nothing within 20 blocks east, west, north and south of it, at any height |
| `/wp protect home 20 35` | The same with 20 blocks along X and 35 along Z |
| `/wp protect home off` | Remove the protected area |
| `/wp remove home`, `/wp list` | Remove one, or show those of this world |
| `/goto protect add oak_planks` | Never break this block. Tags work too |
| `/goto protect remove oak_planks` | Allow it again |
| `/goto protect list`, `/goto protect clear` | Show or empty the list |
| `/goto set breaking false` | Turn digging off completely |
| `/goto set containers false` | Allow breaking chests, furnaces, beds and similar (protected by default) |
| `/goto set sprint false` | Walk only, which also turns parkour off |
| `/goto set parkour false` | No sprint jumping, wide leaps or fast swimming |
| `/goto set bucket false` | No long falls that need a water bucket |
| `/goto set path false` | Hide the route drawn on screen |
| `/goto set maxfall 3` | Longest drop onto land, 1 to 20 blocks. Above 3 will hurt |
| `/goto set range 500` | Only look for blocks and mobs within this many blocks, 16 or more |
| `/goto set range unlimited` | No limit, which is the default |

While you travel, the route is drawn in the world and shows through blocks: a blue line to follow, orange boxes around
blocks it is going to dig out, and a green box around the destination.

Settings are kept in `config/pathwalker.json`.

Opening chat or any other screen pauses the journey, and closing it carries on. A leap or bucket landing is finished
first. The mod also stops by itself when you
are hurt and have 3 hearts or fewer.

## Parkour

On by default. The route is planned for the least travel time, and these moves count:

- Jumping while sprinting, also up and down hills.
- Leaping over gaps of up to 4 blocks on the level, 3 when the far side is one higher, and to blocks off to the side. Over
  lava it keeps to 3. Every jump is worked out first with the game's own movement rules. When it would miss, the player
  goes another way.
- Swimming at a sprint in water at least two deep, coming up for air when needed.
- Dropping up to 100 blocks when you carry a water bucket: the water is poured out just before the ground and picked up
  again. The bucket also catches falls that were not planned. It is not used in protected areas, in the Nether, or over
  blocks that hold water themselves, such as leaves. On a server that stops you from placing water somewhere, turn it off
  with `/goto set bucket false`, since the fall would then hurt.

Sprinting needs more than 3 food symbols, and jumping while sprinting makes you hungry faster. Below that the mod walks,
and leaps over gaps one block wide only.

## Mining

The amount is the number of blocks broken, not items. Naming an ore also mines its deepslate kind. The tool that gets the
drops is chosen from your inventory. Mining ends early when nothing is left to find, no suitable tool is left or your
inventory is full, and then it still returns to the waypoint. It does not return when you stop it or your health gets low.

It leaves blocks that touch lava, that would drop you further than `maxfall`, or that would bring sand down on your head.
Blocks on the never-break list are never mined.

Waypoints are kept for each world or server in `config/pathwalker-waypoints.json`. You can only travel to one in the
dimension you are in. Save them on solid ground: a treetop can't be reached again without placing blocks.

## Crafting

Parts you don't carry, such as planks and sticks, are made from what you do carry. If something is still missing, nothing
happens except that you get a list of it. The amount is rounded up to what the recipe gives.

Recipes that fit the inventory's own 2 by 2 grid are made on the spot. For the others it walks to the nearest crafting
table within 64 blocks. If there is none it can reach, it places one that you carry or makes one, and if there is no
wood to spare it first gets a log from a tree. The new table stays where it was placed. Logs only count as a tree when
leaves that grew naturally are at the top, so log houses are left alone.

Named, enchanted, damaged or filled items are never used up. Closing the crafting table stops it. In single player it
knows every recipe of the world. On a server it knows the ones that come with the game.

## Protected areas

`/wp protect` sets a rectangle around a waypoint, from bedrock to sky, in which neither `/mine` nor `/goto` breaks
anything. You can still walk through it. Blocks to mine are only looked for outside it. The area is deleted with the
waypoint and moves with it when you add the same name somewhere else. If a waypoint can only be reached by digging inside
its own area, travelling to it fails, so keep a door or an open path.

It only holds back this mod. You and other players can still break blocks there.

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
- `./gradlew runClientGameTest` plays the scenarios in a real client. Add `-Pscenario=ladder` to run only some, or
  `-Pscenario=!terrain` for all but some.
