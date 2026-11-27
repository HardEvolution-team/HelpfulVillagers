# Changelog

## 1.10.0
### Added
- JEI/HEI pages: guild halls and every profession (hall picture with its symbol, tools, what the job does, 3D preview), Miner's Marker Torch, Builder's Marker and Blueprint. English + Russian. Requires ArchaicLib 1.47.0+.

## 1.9.5
### Changed
- The original mod file is now downloaded automatically on first start (needs ArchaicLib 1.42.0+): sources and mirrors are listed in `config/archaiclib/originals/` and can be edited there. If the download fails, a banner on the main menu links to the manual download.

## 1.9.4
Requires ArchaicLib 1.23.2+. Summary of everything since 1.8.0 (1.9.0 - 1.9.4):

### Fixed
- Halls in buildings that are not fully closed (a gap in the walls or roof) now cover the whole roofed room, up to 16 blocks from the door, instead of only 6 blocks behind it. Chests further in (with the tools) were not part of the hall, so workers stood at home with "no tool" waiting for a crafter.
- New workers stood idle in their hall: a worker of the same job that had a tool cancelled their tool orders (orders only carry the job name). Waiting orders are dropped only when nobody of the job lacks a tool; one tool in a chest no longer holds back the orders of several workers.
- Workers no longer order a new tool from the crafter while a tool of their job (any mod's pickaxe, axe...) lies in a village chest.
- Workers far from the village (80+ blocks out) now come home at night: they head for the hall entrance as one fixed goal.
- Villagers stuck walking on top of a fence, gate or wall step down beside it; resting villagers no longer park in the hall doorway.
- Miner standing still at its shaft: shafts start on the block the miner stands on, unreachable mouths are given up, ore out of reach is skipped, wiggling in ore niches on the stairs is gone; any worker with "no way" to a target for 20 s picks another goal.

### Added
- Status "no tool (chests N for M)"; `/hvdebug halls` lists item frames that did not make a hall and why; `/hvdebug state` and `/hvdebug minesite`; regression test set in `tools/hvtest`.

## 1.9.3

### Fixed
- New workers stood in their hall without a tool: a worker of the same job that had its tool cancelled their tool orders (orders only carry the job name, shared by all villagers of a job). Waiting tool orders are now dropped only when nobody of the job lacks a tool.
- One tool in the chests no longer holds back the orders of several new workers; a chest nobody can reach does not count.
- Status shows "no tool (chests N for M)" while a worker waits for a tool; /hvdebug lists the active craft orders.

## 1.9.2

### Fixed
- Workers far from the village (lumberjacks 80+ blocks out) did not come home at night: the goal switched between chests and rest spots every few seconds and the path search started over each time. They now head for the hall entrance as one fixed goal first.

## 1.9.1

### Fixed
- Workers no longer order a new tool from the crafter while a tool of their job (any mod's pickaxe, axe...) lies in a village chest, even one out of reach for a moment.
- A tool order still waiting in the queue is dropped as soon as the worker has a tool again.

## 1.9.0
Requires ArchaicLib 1.23.2+.

### Fixed
- Miner standing still near its shaft: the shaft mouth was put on top of a slope or cliff (the height map, not the block it stood on) and once it was below it, it asked for the same unreachable mouth for ever. Shafts now start on the block the miner stands on; a mouth it cannot get back to is given up and a new shaft is started nearby.
- A miner beside a shaft mouth but several blocks below it counted as "in the shaft".
- Miner frozen on an ore vein: the vein search followed ore further than it can reach from the stairs; ore out of reach is skipped and no block takes more than 20 seconds.
- Miner wiggling in an ore niche next to its staircase on the way up: it flipped every tick between "on the stairs, go up" and "beside them, go to the nearest stair" (down). A chosen step is now walked to the end before it looks again.
- Any worker that gets "no way" to the same target for 20 seconds drops that goal and picks another one (was: two minutes of standing, or for ever when it kept moving a little).

### Added
- `/hvdebug state <id>` (one machine-readable line incl. path state) and `/hvdebug minesite <id> x y z`, used by the new regression test set in `tools/hvtest` (`regress.py`: scenarios for old bugs + a soak test that flags any villager frozen for 90 s).

## 1.8.0
Requires ArchaicLib 1.23.0+.

### Changed
- Craft trips are batched: a crafter takes up to 6 queued villager orders of the same kind along (e.g. all the builder's planks, stairs, doors and fences), collects every material in one round of the chests, crafts them at one bench and delivers them together - no more walking to the chest for one log per item.
- At a chest the crafter takes everything the trip needs from it and from the chests right next to it, not one material per walk.
- Craft trips walk with the new path planner (stairs, doors, digging rules) instead of the vanilla navigator.
- The builder fetches the materials of the current build phase first.

### Fixed
- Builder standing "waiting for materials" next to a chest full of cobblestone: dirt in its bag counted as cobblestone, so it never fetched the cobble it needed. Foundation blocks (any filler) and blueprint cobblestone are counted apart now.
- Builder with a bag full of dug-out dirt and sand fetching nothing: it stores the surplus first, then goes for the materials.
- One chest the builder failed to reach hid all the others (it ordered instead of fetching); it tries the next chest that has the items.
- Fetch list and its filters getting out of step after a material was complete (wrong items fetched).
- Builder could not reach the roof: its path may now put up scaffolding inside the site (only where the building stays air); the blocks are booked as scaffold and taken down at the end. After three unreachable stand spots in a row it scaffolds instead of trying spot after spot.
- Builder placing a block under itself, breaking it, placing it again: it no longer climbs down its scaffold when the next block is at the same height or higher, never digs its own scaffold for a path, and helper blocks of any villager may only be taken away after they stood for 30 seconds.
- Builder on the roof walking into it for ever ("drop in" to a spot inside the house right below it).
- The foundation used up the cobblestone the walls needed (dirt and stone go into foundations and scaffolding first); a blueprint's cobblestone is fetched as cobblestone, not as any filler (it kept bringing dirt every few seconds); no supply trips with a full bag.
- The build marker popping off because a villager dug the block under it - paths never dig what a marker, torch, door, sign or ladder hangs on.
- A finished building whose only leftovers are foundation blocks nobody can reach under a wall corner counts as finished (the builder kept circling it).
- Villagers stuck at the end of a path just short of the target, planning the same zero-length path again and again; and pushing for ages against an obstacle the plan did not see or digging a block that never goes (see ArchaicLib 1.23.0).
- Miner standing at the mouth of its own shaft doing nothing (with a player nearby): one path search over the whole spiral ran out of nodes beyond ~20 stairs. Miners now walk their own staircase and tunnel themselves, three stairs per leg, down to work and back up for the chest, a new tool or the night, without teleporting. A miner that cannot get anywhere at its shaft twice in a row starts a new one.
- A miner deep in its shaft that was called to a quarry walks up its stairs first.
- Miners keep working in the rain (their hours follow the clock, not the sky); other workers still go home when it rains.
- Modded pickaxes and axes that declare the tool class without extending the vanilla class count as tools.
- `/hvdebug watched on|off` (testing: act as if a player were near, no teleports); lumberjack status shows digging and path state.

## 1.7.0
Requires ArchaicLib 1.21.0+.

### Changed
- New pathfinding for all jobs (ArchaicLib `ai.path`): villagers plan stairs, ladders, digging through and building steps/pillars as part of the way, and walk it from cell to cell. Miners walk the quarry staircase down and up. No more "on the stairs" status while standing at the bottom, and no more teleports into the pit or out of it.
- Teleports remain only as a last resort after a long time, and never while a player is within 40 blocks (lava emergencies excepted).
- Unreachable targets are recognised at once (the villager picks other work) instead of walking into the corner nearest to them.

### Fixed
- A new quarry skipped every block when no block had been dug yet (the work layer pointed at the air above the ground).
- Miners waiting at the rim on top of the last block of a layer.
- Villagers "climbing out" of the ground under a house or a platform (the escape needs natural rock overhead now).
- Villagers (and Necromancy worker minions) getting stuck in doorways and on corners: they line up with doors and narrow gaps before walking through.
- Villagers walling up house doors: when stuck they no longer put blocks next to doors, gates, ladders, beds, stairs, on house floors, roads or fields, and never while a walkable path to the target exists.
- Blocks a villager put down to get unstuck may be taken away by it again.
- `/hvdebug walk <id> x y z`, `/hvdebug path <id> x y z [cells]` (dev).

## 1.5.0
Requires ArchaicLib 1.18.0+.

### Added
- **Builder** profession (hall: item frame with a shovel or a brick next to a wooden door). Shovel in hand, pickaxe, axe and hoe in the bag.
- **Builder's Marker** (stick + stick + paper + blue dye): choose what to build - the 1.12 village buildings (well, lamp post, small house, hut, butcher's, library, big house, church, blacksmith, small and large field, generated by the game itself), a village path (grass path, follows the terrain), or any structure of the world. Turn, mirror, height and side shift, builder limit, foundation, pause/reset. A see-through hologram shows what is still to be built, red boxes what has to go.
- **Builder's Blueprint** (paper + paper + blue dye): mark two corners, sneak + right-click to copy a building (vanilla structure format, saved in `<world>/structures`, also loadable by structure blocks). Put it into a marker to have it built. Structures saved with vanilla structure blocks show up in the marker list too.
- Builders clear the site, dig (well shafts too), lay the foundation, build bottom-up, then doors/torches/crops, pour water from buckets (refilled at the nearest spring), till farmland and flatten paths with the vanilla tools. Materials come from the village chests; what is missing is crafted by the builder or ordered from the village crafters; raw materials nobody can make are listed on the marker.
- Temporary scaffolding: a dirt/cobblestone pillar to reach high blocks, ladders on the wall to climb out of pits; both are taken down again.
- `/hvdebug build`, `/hvdebug buildsite`, `/hvdebug buildfield`, `/hvdebug exportvillage` (dev).

### Changed
- The profession screen has room for 12 jobs.
- Builder polish: fields are built empty (farmland, water, log border — sowing is the farmer's job; crops in any blueprint are skipped) and lie in the ground: the grass is tilled with a hoe held in hand, missing ground is filled with dirt first and tilled afterwards.
- Water goes in as soon as its basin stands (field channel after the border, well shaft after it is dug and walled) and before the farmland next to it is tilled, so the farmland no longer dries back to dirt. Surface water must be real source blocks; a well is filled from the rim and runs down by itself.
- Buckets are filled before walking to the basin, all at once, only at water that never runs dry (lakes, rivers, 2x2 pools, finished channels) — single water blocks are never taken. Searched around the builder and the site.
- The well blueprint has its roof again (vanilla puts it one block above the well's own box) and no longer asks for the platform stone around the shaft.
- Builders no longer dig away their own ladder rungs while climbing out of a pit, slide down ladders into a pit, never stand inside a basin being filled and swim out of one.
- A site with blocks put off for later is not reported finished until they are retried.
- Villagers no longer trample farmland.

## 1.4.0
Requires ArchaicLib 1.17.0+ (Necromancy 1.10.0+ for minion guards).

### Added
- Miners use a shovel: dirt, grass, gravel, sand and clay are dug with the shovel from the bag, stone and ore with the pickaxe (the best tool for every block, like a player). A miner without a shovel walks home for one as soon as a village chest holds one, even from deep in the quarry.
- Guards that fight bare-handed (Necromancy minions) patrol without waiting for a sword, and pick one up when a chest has it.

### Changed
- Quarry miners only dig what they can see. Ore a block or two behind the pit wall is reached by digging through the wall first (plain stone/dirt only, never a stair, the floor under someone, or anything built).
- Stand spots are picked inside the pit, on the working floor, with a clear view of the block; the miner steps exactly onto the spot before giving it up (no more circling around a block it "almost" reaches).
- Half a minute without getting closer to a block: the block is left for later instead of a minute of spinning.
- Getting unstuck in a pit never digs a stair or the layers below; missing stairs are put back (also stairs above the working layer, checked at every new layer); pillars and bridges are allowed below the working floor, so a miner that fell into a cave climbs out.
- A miner that fell through the floor goes straight back up (teleport after 8 s as a last resort).
- Approaching the quarry: after 90 s without reaching the entry (cliff, river, fence) the miner is put at the entry when the quarry is within 40 blocks.
- Supply trips (torches, buckets, shovel, tools) give up on chests that cannot be reached; a failed shovel trip is retried after 5 minutes.

### Fixed
- Unstick digging could keep digging a block that was out of reach after the villager was pushed away.
- Villagers on a floor they may not break no longer re-plan the same forbidden dig every tick (log spam, wasted time).
- `/hvdebug` shows the AI tasks that are running (`ai=`).


## 1.3.0
Requires ArchaicLib 1.15.0+.

### Changed
- Much smarter movement: villagers jump up steps they used to press against, no more spinning on the spot, swim against currents.
- Stuck workers clear their own way: break the low ceiling or the block in front (only natural terrain underground outside their work area, never the floor or anything built), build a step, bridge or pillar from cobble/dirt in their bag.
- Quarry: miners fix blocked stairs, plug water sources running down the staircase, take over blocks claimed by a miner who walked away or is too slow (no more crew standing around one last block), free their block when going for supplies.
- New hooks `fearsMonsters()` / `defendsItself()` for other mods' workers.

### Fixed
- Miners stuck forever climbing out of a flooded pit (now leave after a minute at most).

## 1.2.0
Requires ArchaicLib 1.9.0+.

### Added
- **Crafter** profession (crafting table in an item frame): takes craft orders from players and other villagers. Recipe lists per job are now editable files in `config/helpfulvillagers/recipes/`, villagers can be taught and made to forget recipes (ghost grid with JEI/HEI "+" transfer). Craft menu has a search box.
- **Quarry marker torch**: place it at the corner of a pit; miners dig it layer by layer with a spiral stair, light it, seal lava and water, mine ore veins in the walls and replace ore stairs with cobble. Settings GUI, upgrade size with maps.
- Hooks for Necromancy minion workers (dig speed, night work, tool wear, fortune).

### Changed
- AI and halls overhaul: several job frames per door, open halls, villagers no longer locked in vanilla houses at night, keep their village when working far away, better pathfinding (doors, fence gates, leaves), no pushing each other.
- Lumberjacks cut leaves in the way and replant all stumps of 2x2 trees; farmers sow empty farmland; storing fills partial stacks and uses all nearby chests.
- Each craft order is assigned to one villager; missing-materials report goes down to raw materials.

### Fixed
- Crafter standing still with NBT recipes (e.g. IC2 insulated cables).
- All crafters getting the same tasks.
- Miners getting stuck in shafts.
