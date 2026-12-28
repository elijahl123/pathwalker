# Pathwalker

A client-side Fabric mod for Minecraft 26.4.1. Type `/goto` and your player travels to a block, mob, player or
coordinates the quickest way it can find: sprinting with jumps, leaping over gaps, swimming, climbing, landing long
falls with a water bucket and, when that is quicker, digging with the best tool you carry or placing blocks to get across
and up. It also rides horses, rows boats and flies far trips with an elytra.

## Install

1. Use Fabric Loader 0.20.1 or newer for Minecraft 26.4.1.
2. Put Fabric API for 26.4.1 (built against 0.170.1+26.4.1) in your `mods` folder:
   https://modrinth.com/mod/fabric-api/versions
3. Put `pathwalker-mc26.4.1-1.47.1.jar` in the same folder and start the Fabric profile.

The `mods` folder is in `%appdata%\.minecraft` on Windows and `~/Library/Application Support/minecraft` on macOS.

## Commands

| Command | What it does |
| --- | --- |
| `/goto home` | Go to the waypoint `home`. A name straight after `/goto` can be a waypoint, a block, a mob or a player, in that order |
| `/goto diamond_ore`, `/goto cow` | Go to the nearest block or mob of that kind |
| `/goto 100 64 -20`, `/goto 100 -20` | Go to coordinates, with or without a height |
| `/goto block diamond_ore` | Go to the easiest one to reach nearby, or search further out if there is none. Tags work too: `/goto block #minecraft:logs` |
| `/goto mob cow` | Go to the nearest one, following it if it moves |
| `/goto player Name` | Go to a player |
| `/goto pos 100 64 -20` | Go to exact coordinates. `~` works |
| `/goto xz 100 -20` | Go to a column at any height |
| `/goto structure village` | Find the nearest village, stronghold, mineshaft or other structure and go there. Single player only |
| `/goto biome desert` | Find the nearest place in a biome and go there |
| `/goto waypoint home` | Go to a waypoint |
| `/goto waypoint death` | Go back to where you last died and pick up your items |
| `/goto stop` | Take back control, also from mining |
| `/pause` | Take over for a while. Works during every trip and task, and so does the K key |
| `/resume` | Go on with what was paused. The K key does that too |
| `/mine diamond_ore 16` | Mine until you have 16 diamonds in your inventory, counting those you had. Tags work too |
| `/mine diamond_ore 16 return home` | The same, then walk to the waypoint `home` |
| `/mine stop` | Take back control |
| `/hunt zombie 5` | Find and kill 5 of a mob and pick up the drops |
| `/hunt cow 3 return home` | The same, then walk to the waypoint `home` |
| `/hunt stop` | Take back control |
| `/fish` | Fish until you stop it, and fight monsters that come near |
| `/fish 10` | The same, until 10 things are caught |
| `/fish 10 return home` | The same, then walk to the waypoint `home`. `/fish return home` works too |
| `/fish stop` | Take back control |
| `/farm field` | Harvest everything ripe around the waypoint `field`, plant it again and pick up what falls |
| `/farm field return home` | The same, then walk to the waypoint `home` |
| `/farm field 10`, `/farm field 10 return home` | The same, but only up to 10 blocks from `field` |
| `/farm stop` | Take back control |
| `/expose chest` | Light up all chests in the loaded land, also through walls. Tags such as `#minecraft:logs` work too |
| `/expose off`, `/expose off chest` | Stop lighting up everything, or only one of them |
| `/expose` | List what is lit up |
| `/putaway home` | Put everything but your hotbar into the chests and barrels in the protected area around `home` |
| `/sortchests home` | Sort what is in those chests and barrels |
| `/transferstorage cave home` | Move everything in the chests and barrels around `cave` to those around `home` |
| `/transferstorage stop` | Take back control |
| `/craft stone_pickaxe` | Craft an item. Gets the materials that are missing, or tells you which it can't get |
| `/craft ladder 9` | Craft at least 9 |
| `/craft ladder 9 home` | The same, using the materials in the chests and barrels around the waypoint `home` first |
| `/craft iron_armor` | A whole set at once: helmet, chestplate, leggings and boots. `iron_tools` and the like work the same way, for every material |
| `/craft torch 16 ladder 9 furnace` | Several things in one go, each with its own amount, planned as one task |
| `/craft stop` | Take back control |
| `/build starter_home home` | Build a small house at the waypoint `home`, getting whatever is missing |
| `/build schematic house.schem home` | Build a schematic at the waypoint `home`, getting whatever is missing |
| `/build schematic house.schem home rotate 90` | The same, turned by 90, 180 or 270 degrees |
| `/build schematic house.schem home storage depot` | The same, with materials and the workshop from your storage area around `depot`. Also works after `rotate 90` and with `starter_home` |
| `/build schematics` | List the schematics you have |
| `/build materials house.schem` | List what a schematic takes |
| `/build stop` | Take back control. The same command goes on later |
| `/procedure get me a full set of iron armor` | Say what you want in plain words. ChatGPT turns it into steps, and the mod carries them out |
| `/procedure stop` | Take back control. So does stopping the step it is on, such as with `/mine stop` |
| `/procedure signin`, `/procedure signout` | Sign in to your ChatGPT account in the browser, or out of it |
| `/procedure` | Show what it is doing, or whether you are signed in |
| `/procedure model`, `/procedure model <name>` | List the models your account may use, or choose one. `default` takes the one OpenAI puts first |
| `/wp add home` | Save where you stand. Add coordinates to save another place |
| `/wp protect home 20` | Break nothing within 20 blocks east, west, north and south of it, at any height |
| `/wp protect home 20 35` | The same with 20 blocks along X and 35 along Z |
| `/wp protect home off` | Remove the protected area |
| `/wp chests home` | Show what the mod remembers about the chests, barrels, crafting tables and furnaces in the protected area around `home` |
| `/wp chests home forget` | Forget it and look again |
| `/wp remove home`, `/wp list` | Remove one, or show those of this world |
| `/goto protect add oak_planks` | Never break this block. Tags work too |
| `/goto protect remove oak_planks` | Allow it again |
| `/goto protect list`, `/goto protect clear` | Show or empty the list |
| `/goto place add oak_planks` | Allow placing this block to get across gaps and up. Tags work too |
| `/goto place remove dirt` | Don't place it any more |
| `/goto place list`, `/goto place reset` | Show the list, or go back to the one it came with |
| `/goto set placing false` | Never place blocks on the way |
| `/goto set surfacefirst false` | Don't climb out into the open first when starting deep in the ground |
| `/goto set breakcost 3` | Count breaking blocks as 3 times the work, so that it digs less. 1 is the real time, 0.1 to 1000 |
| `/goto set wearcost false` | Don't count more for breaking blocks when the tool is worn |
| `/goto set torches false` | Don't place torches while mining |
| `/guard on`, `/guard off` | Hit hostile mobs that come within reach with your sword. Off by default |
| `/guard radius 2` | How close they may come, 1 to 3 blocks. 3 is the default and as far as a player can hit |
| `/goto set batch 8` | Line up 8 blocks at a time while mining. 1 to 64, 16 by default |
| `/goto set wholetrees false` | Stop in the middle of a tree once there is enough wood |
| `/goto set loosewood false` | `/craft` and `/build` take wood from trees only, not from trunks and bits without leaves |
| `/goto set breakpause true` | Wait for a quarter of a second after each block, as the game does. Always so on servers and in worlds open to LAN |
| `/goto set homerange 500` | Go back to a crafting table or furnace in a protected area from up to 500 blocks away rather than make a new one. 300 by default, 0 for never |
| `/goto set breaking false` | Turn digging off completely |
| `/goto set engine classic` | Leave Baritone out and use only Pathwalker's own engine. See [The engine](#the-engine) |
| `/goto set containers false` | Allow breaking chests, furnaces, beds and similar (protected by default) |
| `/goto set sprint false` | Walk only, which also turns parkour off |
| `/goto set parkour false` | No sprint jumping, wide leaps or fast swimming |
| `/goto set bucket false` | No long falls that need a water bucket |
| `/goto set boat false` | Swim across wide water, even with a boat in the inventory |
| `/goto set elytra false` | Never fly, even with an elytra and firework rockets in the inventory |
| `/goto set eating false` | Never eat |
| `/goto set countitems false` | `/mine` breaks that number of blocks, whatever you carry already |
| `/goto set avoid false` | Don't go round monsters and spawners |
| `/goto set pauseonscreen true` | Wait while any screen is open, also your inventory or the chat |
| `/goto set closedoors false` | Leave doors and gates open after going through |
| `/goto set path false` | Hide the route and the blocks lined up for mining |
| `/goto set panel false` | Hide the panel in the corner. Steps are then said in the chat and counts shown above the hotbar |
| `/goto set shulkers false` | Leave the shulker boxes that you carry alone, and those inside chests. See [Shulker boxes](#shulker-boxes) |
| `/goto set maxfall 3` | Longest drop onto land, 1 to 20 blocks. Above 3 will hurt. When stuck somewhere high up with 7 hearts or more, it drops up to 3 further |
| `/goto set range 500` | Only look for blocks and mobs within this many blocks, 16 or more |
| `/goto set range unlimited` | No limit, which is the default |

## Help while typing

- A command on its own shows examples: `/goto`, `/mine`, `/craft`, `/build`, `/farm`, `/hunt` and `/wp`. `/goto set` lists
  every setting with its value.
- After `/goto `, Tab offers your waypoints first, then blocks, mobs and players once you have typed two letters.
- A name that doesn't exist gets the nearest ones back: `/goto zombei` answers `Did you mean zombie?`, and the same goes for
  blocks, mobs, structures, biomes and waypoints.
- `/mine iron_ore` or `/hunt cow` without a number tells you where the number goes.
- When a task ends early, the message says what to do about it where there is something to do: which setting is in the
  way, to make room with `/putaway`, or to try from another place.

## What you see

A panel in the top left corner shows what the mod is doing, for every command:

- the task, such as `Getting Iron Armor`
- `Now`: the step it is on, such as `Getting 7 Spruce Log`
- `Going to`: where it is walking and how many blocks are left
- `Next`: what comes after this step, when it knows
- a count with a bar, such as `Built 367 of 523 blocks`

The edge of the panel is blue while it walks, orange while it works on the spot and yellow while the task is paused. The
panel is hidden with the rest of the display (F1) and under the debug screen (F3).

The same colours are used in the world, where everything shows through blocks: a blue line is the route, orange is what
it breaks (boxes on the route and the block it is on now), yellow is what is lined up, and green is the destination.

The chat is kept for what you need to read later: what a task needs before it starts, how it ended, and anything that
went wrong. Steps such as `Getting 12 Oak Log` no longer go there.

Settings are kept in `config/pathwalker.json`.

The mod stops by itself when you are hurt and have 3 hearts or fewer, unless you carry food to recover with.

## Asking in plain words

`/procedure` takes a wish in your own words, in any language: `/procedure get me a full set of iron armor`, `/procedure put my
stuff away at home and then get 32 oak logs`. ChatGPT answers with a list of steps, which you see in the chat, and the
mod starts on them right away. The steps are the things the mod can do anyway:

- look into the chests around a waypoint, take things out, put things away and sort,
- mine, craft and smelt, hunt, fish and farm,
- go to a waypoint, block, mob, structure, biome or position,
- build a starter home or one of your schematics,
- the basic actions below, for everything in between.

ChatGPT can't do anything else. Every step is checked first: the action has to be on this list, and the blocks, items,
mobs, waypoints and files in it have to exist. It can't give commands of its own or change settings.

Apart from the basic actions, amounts are what you should have in the end. What you carry and what was taken out of chests counts, so nothing is mined that you
don't need. Chests and barrels are only used around waypoints with a protected area (`/wp protect home 20`).

When a step doesn't work out, ChatGPT hears why and can change the plan. It is asked at most 6 times for one wish, and
the procedure ends when the same thing goes wrong twice, when your health is low, or when you start something else.

### Basic actions

These do one thing by hand. The block can be a kind (the nearest one within 64 blocks, or around a waypoint) or an exact
place, and "this chest" is the one you look at. When you ask for a chest, a barrel counts too, but chests come first.

| Action | For example |
| --- | --- |
| Open a chest, barrel, furnace, crafting table and so on | `/procedure open the chest with my diamonds` |
| Put in and take out, also a certain slot | `/procedure put 10 coal in the fuel slot of the furnace` |
| Replace one item with another in the same slot | `/procedure replace the coal in my furnace with charcoal` |
| Place blocks | `/procedure place a chest here and torches around it` |
| Break certain blocks and pick up what falls out | `/procedure break the block I'm looking at` |
| Use a block: doors, buttons, levers, beds, hoes, seeds, bone meal, buckets | `/procedure plant my wheat seeds on the farmland`, `/procedure go to bed` |
| Use an item on mobs | `/procedure breed two cows`, `/procedure shear 3 sheep` |
| Put on, take off or hold something | `/procedure put on my best armor` |
| Eat, drink, throw or drop something, or wait | `/procedure drop my rotten flesh` |

- What it opens stays open for you when that is the last step.
- Here an amount is how many to move, not a total. Slots are input, fuel and output in a furnace, ingredient, fuel and
  bottle in a brewing stand, and numbers from 1 on, row by row, in the others.
- It breaks nothing in a protected area and none of the blocks that you told it to keep, and uses no lava or fire there. It doesn't use a
  bed or respawn anchor in a dimension where that explodes.
- A block needs a full block next to it to be placed against. Which way stairs, chests and the like face depends on
  where you stand, so for a certain shape `/build schematic` is better.

### Your ChatGPT account

You need ChatGPT Plus or Pro, but no API key. `/procedure signin` opens ChatGPT in your browser. Sign in there and allow Pathwalker
to use your plan. Every question counts towards the usage of your plan. You can see that and set a limit for the
app in ChatGPT under Settings > Usage, and disconnect it under Settings > Security and login.

Your sign-in is kept in `.config/pathwalker/chatgpt.json` in your home folder, not in the game folder, and only you can read that
file. Never share it. `/procedure signout` ends the sign-in at OpenAI too. To change to another account, use
`/procedure signout forget` and sign in again.

With each question, OpenAI gets your wish, what you carry and wear, your health and food, your position and dimension, the block you look at, the doors, beds, chests and
other usable blocks within 24 blocks, the names
of your waypoints in it and how far away they are, what the mod remembers about the chests around them (see
[Remembering your chests](#remembering-your-chests)), and the names of your schematics. The
mod doesn't send your player name or the name of the world or server.

This follows OpenAI's [Sign in with ChatGPT](https://developers.openai.com/siwc/token-sharing-open-source), which is a preview and may change.

## Pausing

`/pause` or the K key hands you control in the middle of any trip or task, and `/resume`, the same key or a click on the
message goes on with it. You can change the key under Options > Controls > Key Binds > Pathwalker. It also works while the mod has
a chest or furnace open, but not while you are typing in the chat.

In between you can do whatever you like: walk off, dig, rearrange your inventory and chests, or start another trip or task.
You can pause that one as well. `/resume` goes on with whatever was paused last, and once a task is over a message
reminds you of what is still paused.

- **When it stops:** mostly at once. It first lands a leap, finishes loading a furnace or puts back what it has in hand while
  sorting. In the air with an elytra you have to glide on yourself.
- **When it goes on:** it walks back to where it was, looks again at what you carry and what is still to be done, and carries on.
  In a building it puts in what is missing and replaces what doesn't fit the schematic. Sorting starts over
  with the chests as they are now, and a furnace keeps smelting during the pause.
- **Changing the task:** settings such as `/goto set` and `/goto protect` count from then on. For another amount or place, stop the
  task and start it anew.
- **Dropping it:** with nothing else going on, `/goto stop` drops what was paused last. So does dying, for
  everything that is paused, and leaving the world. If you are in another dimension, go back before `/resume`.
- **With `/procedure`:** a pause holds back all of its steps. A new `/procedure` replaces a paused one.

## With a screen open

Travelling, mining, hunting, eating and going through doors carry on while you have your inventory, the chat, a book or the
advancements open. It waits until you close the screen when

- you use a chest, furnace or anything else that you have to stay with, write on a sign or lie in bed,
- it is about to craft, smelt or build, because it needs the inventory itself, or
- the game itself is paused. In single player that is the Esc menu, which also opens when you switch to another window.
  Press F3+P to turn off that last part.

A leap or bucket landing is always finished first. `/goto set pauseonscreen true` makes it wait for every screen.

## Monsters and new dangers

A step close to a hostile mob counts up to 3 times as long, and one within 16 blocks of a spawner twice as long. So the
route goes round them when that is a small detour and past them when it is a big one. When a monster turns up near the
route, it looks for a way round while walking on. Mobs that only fight back are ignored until they are angry. This is off
during `/hunt`, on peaceful difficulty and in creative mode.

It checks the next 10 steps all the time. When lava or fire has got there, or the floor is gone, it stops and looks for
another way.

When a blow or a slip puts you in lava, in fire, on magma or in powder snow, it gets you out first: it swims or climbs to
the nearest safe block within 12 blocks, or digs the snow away, and then goes on with what it was doing. It does not go
looking for water to put you out.

During `/hunt` and `/fish` it fights back against whatever has hurt you, also when that stands farther away than it
looks for monsters, such as a skeleton.

## When something goes wrong inside the mod

A mistake of the mod's own stops the task instead of the game. A red line in chat says so, you have control, and
`logs/latest.log` has the details. A settings file that can't be read is kept as `pathwalker.json.broken` and never
overwritten. On a server that is slow to answer, it asks the server what you really carry before it believes that
materials are gone or that a placed block took an item.

## When you die

The place is saved as the waypoint `death`, replacing the one before, and a message that you can click takes you back there.
At the end it picks up the items lying within 12 blocks. Items disappear 5 minutes after you die, counted only while that area
is loaded. Nothing is saved when you fall into the void.

## Eating

While it is in control, the mod eats for two reasons:

- **You lost health.** Health only comes back with 9 hunger symbols or more, so below that it eats as soon as you have lost
  half a heart. With 3 hearts or more missing it also fills up the last symbol, because health then comes back up to 8 times
  as fast. It takes the food that gives the most hunger and saturation points you have room for.
- **You are hungry.** It picks the food with the most points and waits until all of its hunger points fit: at 6 symbols for
  steak, 7 for bread, 5 for rabbit stew. It never waits below 4 symbols, so that you can keep sprinting.

After a hit it first walks on for a second, and it doesn't eat to heal while you burn, are under water, or in peaceful, where
health comes back by itself. At 3 hearts it stays put and eats until you are above 5 hearts again, and stops if you are hurt
once more.

It never eats anything that can harm you, such as rotten flesh, raw chicken, pufferfish or spider eyes, nor chorus fruit
and suspicious stew. Golden apples and food with a name are kept. It doesn't eat with a monster within 8 blocks in sight.

## Placing blocks

When it is quicker, or when there is no other way, the mod bridges a gap while sneaking at the edge, or jumps and puts a
block underneath to go straight up. A leap or a short way round comes first, because it uses nothing up. It takes only
blocks on its list: dirt, coarse dirt, cobblestone, stone, deepslate and its cobbled kind, granite, diorite, andesite, tuff,
netherrack, basalt, blackstone and end stone. Add others with `/goto place add`. Sand, gravel, slabs, chests and the like
can't be used, blocks with a name are kept, and so are the items that `/mine` is collecting. The blocks stay where they were
placed.

It places nothing in protected areas, never directly into lava, and not just to look around or to pick up an item.

When you are 12 blocks or more below the open air and the destination is at the surface at least 16 blocks away, it first
finds the best way out and then travels above ground.

While it crafts or builds, it doesn't place what it still needs for that, such as the cobblestone for a furnace. It digs its
way out instead. Only when there is no other way does it use them, and then it gets more.

## What breaking costs

Routes are compared by time. `/goto set breakcost` multiplies the time that breaking a block takes in that comparison: with 5
it walks a long way round rather than dig, and with 0.5 it digs sooner. On top of that a worn tool counts for more: a new
one 1 time, half used about 2 times, nearly used up 4 times. This only changes which way it goes, not what `/mine` breaks.

## Guard

`/guard on` watches for hostile mobs all the time, also while you play yourself. When one comes within the radius and in
sight, your best sword is taken in hand, and it hits as soon as each blow is at full strength. While that lasts the mod stops
travelling, and afterwards you hold what you held before. It needs a sword. Endermen, piglins and others that only fight when provoked
are left alone until they attack, and so are mobs with a name. It does nothing while you are eating or, unless the mod is
travelling or working, while a screen is open, and
`/hunt` has its own way of fighting. It does not reach archers further away or stop creepers from exploding. Many servers
ban automatic attacks.

## Putting things away, sorting chests and moving a storage

These use the chests and barrels in the protected area of a waypoint, so set that first, for example with `/wp add home` and
`/wp protect home 10`.

| Command | What it does |
|---|---|
| `/putaway home` | Puts everything in your inventory into those chests and barrels, except for your hotbar, armor and offhand |
| `/sortchests home` | Sorts what is in those chests and barrels |
| `/transferstorage cave home` | Moves everything in the chests and barrels around `cave` to those around `home`. Both need a protected area |
| `/putaway stop`, `/sortchests stop`, `/transferstorage stop` | Take back control |

`/putaway` first puts things where there are such items already, then wherever there is room. It says so when the chests are full.

`/sortchests` treats all the chests as one: the same items go together in one chest where they fit, half stacks are put
together, and similar items come next to each other, in the order of the game's own list. It carries things from chest to
chest in the empty slots of your inventory, so it needs at least one and is faster with more. Your own things are left alone.
When you stop it halfway, it puts what it can back into the open chest and tells you what you are still carrying.

`/transferstorage` goes back and forth with as much as fits in the empty slots of your inventory until everything has moved.

- Only what is inside moves. The chests and barrels themselves stay where they are, so there have to be some at the other end.
- Things go to where there are such items already, then wherever there is room. `/sortchests` tidies up afterwards.
- What you had with you stays with you. Tools, weapons and food out of the chests aren't used on the way.
- When the chests at the other end are full, it brings back what didn't fit and tells you how much is left.
- When the two waypoints are at least 30 blocks apart, it packs things into empty shulker boxes without a name, yours or those in the
  chests, and unpacks them at the other end. Over 110 blocks and with three boxes, that took less than half the time. Boxes that have something in them move as they are.
- When you stop it halfway, it tells you what you are still carrying. Give the command again to go on with the rest.
- Both waypoints have to be in the same dimension.

They use normal and copper chests, barrels and shulker boxes that stand there, up to 20 blocks above or below the waypoint. Not
trapped chests or ender chests. Those that it can't get to without digging, and chests that can't be opened because something is on top, are left as
they are and counted in the message. A barrel opens with a block on top as well.

Everything on this page about the chests around a waypoint goes for barrels and standing shulker boxes too, also for `/craft`,
`/build` and `/procedure`.
To keep something out of all this, put it in a trapped chest or outside the protected area.

## Shulker boxes

A shulker box that stands in a protected area is used like a chest. One that you carry works as extra room: the mod puts it
down next to you, moves things in or out, breaks it and takes it along again. That takes about 5 seconds.

| Command | What it does with shulker boxes |
|---|---|
| `/build` with a storage area | When the storage is more than 40 blocks away, it packs what it needs last into boxes there and unpacks them at the site, so it goes back and forth less. Boxes full of materials in the chests are taken as they are |
| `/build` without one | Uses materials in the boxes you carry, and packs what it gathers into them before it makes chests |
| `/craft` | Uses materials in the boxes you carry. With a waypoint also those in boxes inside the chests, which it brings back |
| `/mine` | Packs what it mined into your boxes when your inventory is full, and goes on. What is in the boxes counts for the amount |
| `/putaway` | Empties boxes into the chests if everything fits, and puts the empty box away as well. Not those in your hotbar |
| `/sortchests` | Puts each box next to the things it holds most of. What is inside stays inside |
| `/transferstorage` | Packs things into empty boxes when it is at least 30 blocks, and empties them at the other end. Full boxes move as they are |

- Only boxes without a name are packed: empty ones, and those that hold the same thing already. `/putaway` doesn't empty a box with
  a name either. So give a box a name in an anvil to keep it as it is. Materials in it are still used for building and crafting.
- `/build` takes a box out of the storage area only for the materials in it or to save a trip. When the building stands, you still
  carry that box, and it says so.
- It puts a box down only where nothing can happen to it: on solid ground, away from lava, water, hoppers and deep holes.
- `/pause` waits until the box is back in your inventory. If you stop while one is standing there, it tells you where.
- `/farm`, `/hunt`, `/fish` and the other commands don't use the boxes you carry. Boxes and what is in them are left out of what
  [`/procedure`](#asking-in-plain-words) sends to ChatGPT.
- `/goto set shulkers false` turns all of this off, except that boxes standing in a protected area still count as chests.

## Remembering your chests

In the protected areas around your waypoints, the mod remembers which chests and barrels there are, what was in them when they were last
closed, and where your crafting tables and furnaces are. It notices this by itself whenever you are near, and also
sees what you take out and put in by hand. It only sees inside a chest when you or the mod open it.

- `/craft ... home` and `/procedure` go straight to the chests that hold what they need. When every chest is known and
  something isn't there, they don't go home just to look.
- `/build` with a storage area, `/putaway`, `/sortchests` and `/transferstorage` don't open chests that they know already without a reason.
- Crafting and smelting go back to a crafting table or furnace in a protected area up to 300 blocks away
  (`/goto set homerange`), unless there is one within 64 blocks or you carry one. If it can't be reached, a new one is made.

When a chest turns out to hold less than remembered, or is gone when the mod gets there, it looks into all of them again.
Something that was added without you, by another player or a copper golem for example, is only noticed the next time that chest
is opened, so use `/wp chests home forget` then. Chests with a hopper beside them are always looked into again.

This is kept in `config/pathwalker-stock.json`, for each world by itself.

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

## Boats

With a boat in your inventory it rows over wide water, which is about twice as fast as swimming. It puts the boat on the
water, gets in, rows, gets out, breaks the boat and picks it up again. That takes about 4 seconds, so it only does so for
crossings of about 30 blocks or more. The boat needs open water: at least 3 blocks wide, with two blocks of air above.

It breaks the boat with your sword or axe, which wears it a little. If it can't pick the boat up again in a few seconds, it
goes on without. A boat with a chest is never used. When you stop it on the water, you stay in the boat, and the next
command goes on from there. If you are already in a boat of your own, it rows that one and leaves it where it gets out.

## Flying with an elytra

When the goal is at least 150 blocks away and you carry an elytra and at least two firework rockets, it flies most of the
way. It puts the elytra on in place of your chestplate, takes off as soon as there is open sky above, lands near the goal,
puts back on what you wore, and walks the rest. `/goto set elytra false` turns that off.

- It glides as much as it can and only uses a rocket to climb, about one for every 200 to 250 blocks.
- It never uses rockets with a firework star, since those explode and hurt you. An elytra needs 40 uses left, and it comes
  down when there are only 12.
- It stays above the ground and trees that are in sight. When the land ahead hasn't loaded yet, it circles until it has.
- If the rockets run out, it glides on as far as it can and walks from there.
- `/goto stop` in the air gives you control at once, so you have to land yourself. Your chestplate goes back on when you are
  on the ground.
- It doesn't fly in the Nether or the End, or when you wear something with Curse of Binding.
- Other commands that go somewhere far, such as `/mine` or `/build`, fly there too.

## Horses

Sit on a tamed horse, donkey or mule with a saddle and use `/goto`. It rides there, finding a way that the horse fits
through: 2 blocks wide and 3 high. It charges jumps for gaps, fences and walls as far as this horse can jump, swims across
water, and keeps clear of lava and falls that would hurt. It doesn't dig, place blocks or open doors from the saddle.

If the horse can't get all the way, you get off when no more than 64 blocks are left and walk the rest. The chat says where
the horse stays. From further away it stops and tells you. If you fall into deep water and off the horse, it says where the
horse was and goes on without. Horses swim slowly, about 2 blocks a second, so a boat is much faster across a wide sea.

`/goto stop` leaves you in the saddle. You can get on or off on the way, and it plans again. For other commands, such as
`/mine`, and for `/goto waypoint death`, get off first. Camels, llamas and pigs are not supported.

## The engine

On foot, [Baritone](https://github.com/cabaletta/baritone) finds the way and walks, digs and places blocks. It comes inside
the Pathwalker jar, so there is nothing else to install, and it stays out of sight: its chat commands, messages and lines
are off. Your commands, your settings and the panel work as described here.

- Every block that Baritone wants to break or place is checked against your rules right before the click, not only when the
  way is planned: protected areas, never-break blocks, containers, blocks to place, things a task needs to keep, and lava.
- Pausing, eating, guarding, landing with a bucket and coming up for air wait for the end of a jump and then take over.
  Lava is the exception: there, getting out comes first.
- Pathwalker's own engine does what Baritone doesn't: horses, boats, elytra, leaping to the side, diving, scaffolding,
  climbing around on a building site, and searches in land that isn't loaded. It also takes over when Baritone finds no way.
- `/goto set engine classic` uses Pathwalker's own engine for everything, and `/goto set engine baritone` goes back.

If you have Baritone installed as a mod of its own, the newer version of the two is used.

## Long searches

Most routes are found at once. When one takes longer, the search goes on in the background, and after half a second you set
off with the best route so far. The better one takes over on the way, so the line on the screen may change. While it
builds from a schematic, it searches without the background, because the building changes all the time.

Working out what to gather and craft also happens in the background while a task runs, so the game doesn't stutter
when it decides what to do next. If a step fails twice from the same spot, for example at the edge of a pool under a
low ceiling, it looks for another way round instead of trying the same step again.

## Mining

The amount is the number of items you end up with: with 10 diamonds in your inventory, `/mine diamond_ore 16` gets 6 more.
With 16 it tells you that there is no need to. For blocks that drop things by luck or nothing at all, such as leaves and
glass, it counts the blocks it breaks. `/goto set countitems false` makes it do so for all blocks. If you carry a Silk Touch tool and
another one that works, it uses the other. With Silk Touch only, it counts the ore blocks. Naming an ore also mines its deepslate kind. The tool that gets the
drops is chosen from your inventory. Mining ends early when nothing is left to find, no suitable tool is left or your
inventory is full, and then it still returns to the waypoint. It does not return when you stop it or your health gets low.

Blocks that make up the ground are mined another way than ores, wood and everything else, because there is always another one next
to them. These are stone, deepslate, granite, diorite, andesite, tuff, cobblestone, dirt and other soil, sand, gravel, sandstone,
terracotta in badlands, netherrack, basalt, blackstone and end stone. It doesn't line them up. It takes whatever is within
reach, the nearest first, goes on to the next without a break and walks only when nothing is left to reach. Only blocks that
it can reach have a yellow box. `/mine cobblestone` also digs stone and `/mine dirt` also takes grass blocks, since they drop the
same item.

It mines everything else in batches. Before it sets off it lines up as many as 16 blocks that are close together, and breaks no others of
that kind until these are done. Yellow boxes show them through walls, and the one it is breaking is pink. It takes the batch
with the least walking for each block, so a vein comes before a single block that is up to 8 blocks closer. It looks for the
real way to as many as three batches in different places, so one behind a lake or thick rock comes after one that is quicker
to get to. No batch has more blocks than you still need. `/goto set batch 8` changes the size, from 1 to 64. A tree always counts as one batch, whatever
its size, and it goes to the nearest one. Trees that touch, as in a dark forest, are told apart by their trunks.

`/mine`, `/craft` and `/build` finish the tree they have begun, so that no bits of it stay in the air. You can end up with more logs than
you need. `/goto set wholetrees false` makes them stop as soon as there is enough. With a full inventory `/mine` still cuts the rest of
the tree and leaves on the ground what doesn't fit. It doesn't cut holes through other trees on the way to a log or to what dropped.

Once it has begun a vein, it lines up the rest of it, also across corners, before anything else, unless it has enough or
can't get to it. It may still dig through other blocks on the way, which are orange. If the top of a tree is out of reach and you carry nothing to climb
on, it digs up some dirt nearby first. Leaves in front of a log are cleared away. The crown of a giant jungle or spruce tree falls apart
while you are up there: it avoids leaves and vines that are about to go, but a fall can still happen, so go there with full health.
Logs that land more than 10 blocks up in such a crown are left there.

If something much closer comes into sight on the way, it goes there instead.

What drops is picked up along the way: after each block it goes to the next block or the next item, whichever is quicker to
get to, and leaves nothing further than 8 blocks behind. Under a tree it picks everything up after the cutting. It does not
go for items that you didn't ask for, though you still pick up those you walk over.

Minecraft makes you wait for about a quarter of a second after each block you break. In your own single player world the mod
leaves that out whenever it digs, which is faster than you could dig by hand. `/goto set breakpause true` brings the wait back.

It leaves blocks that touch lava, that would drop you further than `maxfall`, or that would bring sand down on your head.
Blocks on the never-break list are never mined.

In flowing water it holds its place against the current while it digs, standing on the ground where the water is shallow and
floating with your head out where it is deep. Items that drift away are followed.

It keeps out of the water when it can. Blocks that border on deep water come last: it takes one on dry land instead unless
that takes about 20 seconds longer for each block. What lies below a lake, a river or the sea it digs for from dry land, since a shaft
that begins in the water fills up with it. If you are swimming, it goes ashore first. That also goes for `/goto` to a place
below the ground. When there is nothing but water in the loaded area, it says so and stops. If there is no other way than
under water, it goes up for air in time, and leaves blocks that take longer to break than you can hold your breath.

If you carry torches, it places one wherever it mines when the light there is 7 or less, so that no monsters appear around
it. That goes for caves and for the surface at night. It does not light the tunnels on the way there. Without torches it tells
you once and goes on.

Waypoints are kept for each world or server in `config/pathwalker-waypoints.json`. You can only travel to one in the
dimension you are in.

## Hunting

The command is `/hunt` because Minecraft has its own `/kill`. The amount is the number of mobs killed by you. It
fights with the sword or axe in your inventory that does the most damage over time, keeps its distance between blows, and
runs from a creeper whose fuse is lit until it goes out. Creepers that come in a group often blow up all the same, and those do
not count. If another monster hurts you on the way, it fights that one as well. It does not put on armour or
use a shield or bow, so dress for the fight first.

Mobs with a name, on a lead or tame, young animals, and animals in protected areas are left alone. If no other is in sight, it
walks around to look for one, up to 48 times 80 blocks or as far as `/goto set range` allows. When it finds no more, it
still returns to the waypoint. With 5 hearts or fewer and nothing dangerous near, it waits for you to heal if you are fed well
enough. At 3 hearts it stops where it is and does not return, so watch it at night.

## Fishing

`/fish` needs a fishing rod in your inventory. It casts from where you stand if there is open water in front of you, where
treasure can bite, and otherwise walks to a better place at the shore within 64 blocks or looks further away. Where
there is only a small pool, it uses that. A catch counts whether it is a fish, treasure or junk, and what lands short of you is
picked up. Fish bite about half as often without open sky above the water.

It fights monsters that it can see within 5 blocks, creepers within 7, and those that shoot within 8, as well as anything that
hurts you, and then goes back to fishing. Animals, villagers and pets are left alone, and so are endermen, zombified
piglins and others that only defend themselves, until they attack. It does not swim after monsters. When one attacks
from the water, such as a drowned with a trident, it gets away and fishes somewhere else. A trident takes up to 4 hearts even
in iron armor, so that can go wrong. As with `/hunt`, wear armor and carry a sword at night, and note that it stops at 3 hearts.

It ends early when your inventory is full or no rod is left. Plain rods are used until they break. Rods that are enchanted or
have a name are put away with 5 uses left, and the one with the most enchantment levels is used first.

## Farming

`/farm field` harvests what is ripe in the protected area of the waypoint `field` (see [Protected areas](#protected-areas)), up to 128 blocks to each side.
Without a protected area it goes 24 blocks to each side, and `/farm field 10` sets another distance. It looks up to 32 blocks above and below the waypoint.

| Plant | What it does |
| --- | --- |
| Wheat, carrots, potatoes, beetroots, nether wart, cocoa | Harvests what is fully grown and plants the same again |
| Sweet berries, glow berries | Picks them and leaves the plant |
| Sugar cane | Cuts all but the lowest block |
| Melons, pumpkins | Takes those that hang on a stem. Any others stay, as you may have put them there |

- What isn't ripe stays. So do torchflowers and pitcher plants, because they give no seeds back, and everything on your list of blocks to keep.
- The seeds come from the harvest and from what you carry. When they run out, it tells you how many places are still empty. When you stop it halfway,
  the last places may be empty too.
- If you carry a tool with Fortune, it uses that, which gives more and doesn't wear the tool out on most plants.
- It breaks nothing else around the fields, so a fenced field needs a gate.
- With fewer than 4 empty slots it harvests one plant at a time, and it leaves what doesn't fit. `/putaway home` empties your inventory into your chests.

Jumping on farmland ruins it. So the mod no longer jumps on fields, whatever the command, unless it is stuck there. It rather goes round a field than leap or drop onto it.

## Lighting up blocks

`/expose diamond_ore` draws a bright box around every block of that kind, which you can see through walls. Far away the boxes are drawn larger
than the block, so that you can still spot them. Naming an
ore also lights up its deepslate kind. You can light up several kinds at once, each in its own color, and it goes on
until you use `/expose off` or quit the game. It works while you play and while the mod is in control.

It covers all the land that is loaded, which goes about as far as your render distance, and follows you as you move. New blocks near you light
up within half a second and further away within a few seconds. Of something very common it lights up only the nearest 1000. When it has looked everywhere it tells
you how many there are and where the nearest one is.

It only shows blocks, so a chest in a minecart does not light up. Many servers forbid seeing through walls, so ask before
you use it on one.

## Crafting

You can ask for several things at once, such as `/craft iron_armor` or `/craft stone_pickaxe stone_axe torch 16`. It then
plans all of it as one task: one trip for all the wood, one for all the ore, and everything smelted together. A set is a
material followed by `_armor` (helmet, chestplate, leggings, boots) or `_tools` (pickaxe, axe, shovel, hoe, sword). A
waypoint goes last, as before.

So `/craft diamond_armor diamond_tools` mines all 35 diamonds first and then crafts all nine things. That is the same with a
waypoint at the end or with shulker boxes, whichever order you name the items in. With several kinds of ore, it gets all that your pickaxe can
mine before it smelts or crafts anything. Only a tool that it needs for the rest is made in between.

Parts you don't carry, such as planks and sticks, are made from what you do carry. The amount is rounded up to what the
recipe gives. If something is missing, it lists what it will get and then goes out for it:

- When any wood will do, it goes to the nearest tree of any kind, and looks again after each tree.
- It chops trees, digs stone, sand, clay and other natural blocks, mines ores and picks flowers and the like. It mines in the
  Nether and the End only what is found there, while you are there.
- It makes the pickaxe that an ore needs first, so `/craft iron_pickaxe` works with an empty inventory. When a pickaxe wears
  out on the way, it makes a new one, or the one you asked for if it carries enough for that already.
- Stone for furnaces and the like comes last, since most of it turns up while digging for ore.
- When the inventory is full, it crafts what it can to make room, and goes on. If that doesn't help, it stops.
- It smelts ores, sand, stone and so on at the nearest empty furnace within 64 blocks, goes back to one in a protected area, or
  makes one. It burns coal, or
  planks for small amounts, and waits there. Closing the furnace stops it, and what is inside stays there.
- When there is a lot to smelt and stone is close by or in your inventory, it makes up to four furnaces and uses them at
  the same time, as long as each one saves more time than it takes to make. It doesn't do that next to furnaces of your own in a protected area.
- It gets all the wood before it digs down, and makes the better pickaxe before it mines the bulk of the stone.
- It fills the crafting grid with whole stacks, so a chest full of planks or sticks takes one go.
- It kills cows, pigs, sheep, chickens and rabbits for leather, wool, meat and feathers, sparing the same ones as `/hunt`.

Protected areas and never-break blocks are left alone here too. What it can't get, it names before it starts: anything
that comes from monsters (use `/hunt`), from crops, from chests or from villagers. When it can't find something on the way, it stops and tells you.
In creative mode it only lists what is missing.

Recipes that fit the inventory's own 2 by 2 grid are made on the spot. For the others it walks to the nearest crafting
table within 64 blocks, or back to one in a protected area (see [Remembering your chests](#remembering-your-chests)). If there is none it can reach, it places one that you carry or makes one, and if there is no
wood to spare it first gets a log from a tree. The new table stays where it was placed, unless it has to go elsewhere for more materials. All logs that touch each
other count as a tree when leaves that grew naturally are on them. It also takes loose wood without leaves: fallen trunks, stumps, and bits that were
left in the air. It leaves logs alone that touch planks, stone bricks, torches or anything else that doesn't grow, and huts made of nothing
but logs. A bare post on the ground looks just like a trunk, so protect one that you want to keep with `/wp protect`, or turn loose wood off with
`/goto set loosewood false`.

With a waypoint at the end, such as `/craft iron_pickaxe home` or `/craft ladder 9 home`, it also uses what is in the chests
in the protected area around that waypoint (see `/wp protect`), up to 20 blocks above and below it. If you carry everything
already, it crafts right away. Otherwise it goes there, looks into the chests that it doesn't know yet until it has found enough, takes what it needs and
crafts. Only what isn't there either is gathered elsewhere, for all the items in one go, if need be with a tool from the chests. If the materials don't fit in
your inventory, it goes back for more. What is left over is put back at the end. When one of the items can't be made, it says so before it starts on the others. Barrels and [shulker boxes](#shulker-boxes) count as chests. Trapped chests are left alone.

Named, enchanted, damaged or filled items are never used up, and tools and armor are never melted down. Closing the crafting table stops it. In single player it
knows every recipe of the world. On a server it knows the ones that come with the game.

## Building

`/build starter_home` puts a 5 by 5 house around a waypoint, with the waypoint in the middle of the floor and an oak door to
the south: a floor, walls and roof of oak planks, oak logs in the corners, and a crafting table, furnace, double chest and bed
inside. Save the waypoint where you stand on the ground.

You need one log of any wood to begin with, or a crafting table. The table is made first and placed next to the site. Then
it gets what you don't carry already: 41 oak logs from trees for a whole house, 8 stone and 3 wool of one colour. Without a
pickaxe it makes a wooden one, which takes one or two logs more. Wool comes from the nearest sheep, by shearing if you carry
shears and otherwise by killing them. Lambs, sheep with a name or on a lead, and sheep in protected areas are left alone. If
none are in sight it walks around to look for some. Everything is made at the table, which then goes into the house. In
creative mode it just builds.

Only natural blocks such as grass, dirt, stone and trees are cleared away for it, also when the waypoint has a protected area.
If anything else is in the way, or there is water next to the site or the ground drops by more than two blocks, it says so and
doesn't build. It works in the Overworld only.

When it stops for any reason, give the same command again: it finishes what is there. There is no light inside, so
place a torch to keep monsters from appearing.

## Building from schematics

Put the files in the folder `schematics` inside your game folder, on a Mac `~/Library/Application Support/minecraft/schematics`.
It reads `.schem` (WorldEdit), `.litematic` (Litematica) and `.nbt` (structure blocks). The old `.schematic` format doesn't
work: open such a file in WorldEdit and save it again. A name with a folder or a space in it goes in quotes.

`/build schematic` puts the middle of the building at the waypoint and its lowest layer at the waypoint's height. Then it

1. checks which materials you carry. If something is missing, it looks into the chests and barrels in the protected area around the
   waypoint (see `/wp protect`) and uses what it finds there, also to craft the rest. So you can put materials there
   before you start, or go on later without carrying them.
2. tells you if there are things that it can't get. It builds the rest without them. Once you have them, carry them or put
   them in one of those chests and give the same command again.
3. adds up the raw materials for everything that is still missing, such as "80 Cobblestone, 14 Oak Log", and gathers all of
   them, one material after another. Then it crafts the rest, with things of the same material one after another. If that is more than fits in
   your inventory, it makes chests, places them next to the building and keeps the materials there.
   What has to be smelted goes into a furnace first, as soon as the material for it is there. While that burns, it gathers
   the other materials, crafts and builds. When the furnace is done, it comes back for the items. See below.
4. clears the ground, builds two layers at a time from the bottom and climbs on dirt or similar blocks, which it takes away in
   the end. Before it starts on two layers it stands still for up to 6 seconds and works out the order of the blocks, where to
   stand and which blocks to climb on, see below. The chests stay. Doors, gates and trapdoors that are open in the schematic are opened once everything
   stands, and stay open when it walks through them later. If a block it stood on ends up in a room without a way in,
   it takes out a block of the building, gets it, and puts the block back from outside.
   Rooms with a door, a ladder or another way in keep their dirt until the end. Then it takes away one heap after the other
   and puts up new blocks only right beside them, so it doesn't leave a new heap behind.
   If there is no other way to a spot, it may go through the building once and put those blocks back. It does that again only
   when more has been built since. Something it can't get done after many tries it leaves out, and tells you at the end.

In a world of your own it waits half as long between two blocks as the game does when you hold the button. With
`/goto set breakpause true`, and always on servers and in worlds opened to others, it keeps the game's wait.

From your own chests it only takes what the building needs. It doesn't look into trapped chests or
chests more than 20 blocks above or below the waypoint, and it leaves named, enchanted and worn items alone.

### Planning

Before each two layers it compares hundreds to thousands of ways to place all their blocks and takes the quickest. For each
way it works out how long the walking takes, how many blocks to climb on it needs, what can still be seen and clicked on from
where, and whether the player would end up walled in. It then follows that plan stop by stop. If something doesn't work as planned
it remembers that and plans the rest again, which takes less than a second. The panel says "Planning where to build from" meanwhile.

- It runs next to the game on up to 4 processor cores, so the game doesn't stutter.
- In buildings of 500 blocks and more, blocks that it stood on are part of the plan as well and go as soon as they are no longer needed
  and the player is near. Smaller ones are cleaned up at the end.
- While building it no longer jumps over gaps, since a jump that falls short hurts.
- With scaffolding it goes from column to column as described below and doesn't plan.
- What the plan has no way for is tried from wherever it can be seen, as before.

### Smelting

- It fills a furnace with up to 64 items and leaves. If there are several furnaces in the storage area, it divides the items
  among all that are empty, so more furnaces there make it faster. Without a storage area it uses one furnace.
- It builds only up to the layer that needs something from the furnace. If nothing else is left to do, it goes to the furnace
  and waits. The same goes if the site is so far away that the furnace would stand still.
- If you stop it, the items stay in the furnace, and it tells you where that is. Give the same command again and it gets them.
- If someone takes the items or the furnace away, it gets the material once more.

`/craft` still waits at the furnace, since it has nothing else to do.

### Scaffolding

If you carry scaffolding, or some is in the chests at the site or in the storage area, it uses it for buildings that are
higher than 3 blocks. It puts up single columns next to the walls, climbs them, builds from there and takes them down
again. It then needs only a few dirt blocks for the spots that scaffolding doesn't reach. A column has to be nearly as high
as the building, so bring at least as many pieces as the building has layers. With more it has several columns at a time.
It doesn't craft scaffolding, and with too little it climbs on dirt as before. In the end the scaffolding is in your
inventory. The starter home is low enough to do without.

### What it can and can't clear away

It only clears away natural blocks. If something else is in the way it says so and doesn't build. When it stops for any reason, the
same command goes on where it was, also after a restart. In creative mode it needs no materials.

Logs, stairs, trapdoors and the like that need a certain side to be clicked get a helper block next to them first, which it
takes away afterwards. It tries up to three sides for each and then goes on with something else.

What it can't do: water and lava, what is inside chests, the text on signs, opening trapdoors and doors that the schematic
has open, and mobs or paintings. A block that
could only be placed from inside the ground may face another way than planned, and it tells you where.

### With a storage area

Add `storage` and a second waypoint to use a place where you keep things, however far it is from the site:

```
/wp add depot
/wp protect depot 10
/build schematic house.schem home storage depot
/build starter_home home storage depot
```

- The waypoint needs a protected area, since that says which chests and barrels belong to it: those inside it, up to 20 blocks above
  and below.
- For a schematic it goes there when something is lacking after a look into the chests at the site. It takes what it needs,
  as much as fits at a time, and comes back for more.
- Materials that don't fit in the inventory go into the chests there. It only puts chests next to the site when those are
  full. What it put there stays there when the building is finished.
- Once it has all the raw materials for a schematic, it goes back there to smelt and craft everything. Only a tool that it
  needs for gathering is made on the way.
- If there is a crafting table or a furnace in the area, it uses those and doesn't make its own. The furnace has to be a
  normal one. If it can't get to them, it goes on as it would without them.
- For the starter home it goes there first, takes finished parts, then planks, logs, cobblestone and wool, and crafts the
  rest there. It leaves nothing there.
- If it can't get to the area or there are no chests, it says so and gathers the materials.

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
where they will really be. You stand still meanwhile, and the distance reached is shown in the panel.

Generating land keeps the processor busy and adds it to the world save, as if you had explored it. A block that does not
exist in this dimension is searched for until you stop it.

## The right biome for what you need

Many things only occur in some biomes: dark oak in dark forests, cherry in cherry groves, red sand in badlands, blue orchids in
swamps, warped stems in warped forests. When none is in sight in single player, `/mine`, `/craft`, `/build` and `/goto` go
straight to the nearest biome that has it. The world's seed tells where that is, so no land has to be generated on the way
there. You get the biome, the distance and the place in the chat.

- What is in sight comes first, and so does anything much closer that comes into sight on the way.
- Biomes with plenty of it go before those with only a little, unless those are over 300 blocks closer.
- If there is none at the first place, it tries up to five more, and then looks everywhere around you as before.
- When any kind will do, such as any wood for a crafting table, `/craft` takes the kind whose biome is closest.
- It looks up to 20,000 blocks away. If none of the biomes is within that, it says so and names them. `/goto set range` can make that less.
- On a server the seed is unknown, so there it only tells you which biomes to look for.
- Stone, coal, iron, sand and the like can be anywhere, so those are searched for all around you.
- Biomes from data packs and other mods aren't known.

## Structures and biomes

In single player the world's seed tells where structures and biomes are, so nothing has to be generated to find them. You
get the kind, the place and the distance in the chat, and then the trip begins. `/goto stop` ends the search or the trip.

- Families such as `village`, `mineshaft`, `shipwreck` and `ruined_portal` stand for all of their kinds. For one kind, use its
  own name, such as `village_desert`. Tags work with `#`, such as `/goto biome #minecraft:is_forest`.
- At the surface you arrive next to the building, or in the middle of a village. Strongholds, mineshafts, trial chambers,
  ancient cities and everything in the Nether are entered, digging if needed. For buried treasure you arrive above it.
- A structure under water is reached at the surface of the water.
- The nearest one counts, also when you have been there before. Structures and biomes of another dimension can't be found from here.
- Biomes are searched for up to 6400 blocks away, structures as far as Minecraft's own `/locate` looks. `/goto set range`
  can make that less.
- A server doesn't tell where its structures are, so there `/goto structure` can't work, and `/goto biome` only knows the area that is loaded.

## Limits

- It plans through loaded chunks. A longer trip is made in stages, and it changes over to a better way as soon as it
  sees one, but it can still meet a dead end.
- Mobs and players are only found while the game shows them to you, which for most is 100 to 160 blocks or less.
- On a server, blocks are only found in loaded chunks, because the server does not tell anyone its seed.
- It avoids lava, fire and similar, and comes up for air, but it fights only during `/hunt` or with `/guard on`.
- It opens wooden and copper doors and gates and closes them behind it, also those that were open already. It does not use iron doors or trapdoors.
- Many multiplayer servers ban automatic movement. Check the rules before using it on one.

## Build and test

Needs Java 25, and Baritone in the folder `libs`, which is not part of this repository. To put it there, get the branch
`pathwalker-26.4` of the Baritone fork and run this in its folder `loom`:

```
./gradlew publish -Pto=<this folder>/libs
```

`baritone_version` in `gradle.properties` says which version is used. It ends up as a jar of its own inside the Pathwalker jar,
under `META-INF/jars`, and can be replaced there by another build of the same version of Baritone.

- `./gradlew build` builds the jar into `build/libs` and runs the path search tests.
- `./gradlew runClientGameTest` plays the scenarios in a real client. It leaves out drawing the screen and doesn't wait for real time,
  which makes it many times faster than playing.
- Add `-Pscenario=ladder` to run only the scenarios with that in their name, several with commas, or `-Pscenario=!terrain`
  for all others. `-Pscenario=1/3` runs a third of the short ones, so three copies of the project can share the work.
- Add `-Pengine=baritone` or `-Pengine=classic` to choose what moves the player, and `-Pseed=pathwalker` for the same world every time.
- Add `-Prepeat=5` to run every chosen scenario five times, for those that only fail now and then.
- Add `-Pphotos` to save pictures of some of them in `build/run/clientGameTest/screenshots`.

## Licenses

Pathwalker itself is All Rights Reserved. The jar also contains Baritone, by leijurv and contributors, as a library of its
own. Baritone is under the GNU Lesser General Public License, version 3 (LGPL-3.0), and so are the changes made to it for
Pathwalker. The texts of the LGPL and the GPL are in the jar, in `META-INF/licenses/baritone`, next to a notice with the
address of the source code.
