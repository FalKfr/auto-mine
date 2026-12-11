# Smart Auto Miner (Fabric, Minecraft 1.21.11, client-side)

Auto-mines an area with a 3x3 drill pickaxe. Area from typed coords or a Litematica schematic.

## Get the jar from GitHub (no setup on your PC)
1. Create a new GitHub repo and upload everything in this folder (keep the `.github` folder).
2. Open the repo -> **Actions** tab -> the `build` workflow runs by itself (or press "Run workflow").
3. When it's green, open the run -> **Artifacts** -> download `smart-auto-miner`.
4. Unzip it, put the jar (NOT the `-sources` one) in your `mods` folder with Fabric Loader + Fabric API for 1.21.11.

If the build is red, open the failed step and send me the error text.

## Use it
- **K** = menu, **J** = start/stop (both rebindable in the menu or Controls)
- Hold the 3x3 pickaxe, stand on top of the area, press START.
- Red lines = area outline. Aqua line = planned route. Yellow squares = next 3x3 slabs. Green square = slab being broken now.
- Keep cobblestone/dirt/netherrack etc. in your inventory for sealing lava/water.

See HOW_IT_WORKS.md for the full logic.
