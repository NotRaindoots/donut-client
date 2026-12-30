# Donut Client 7.0

A **vibecoded** client-side Fabric mod for **Minecraft 1.21.11** with visual tools, movement modules, schematic building and streaming overlays.

**Basehunter** maps the ground you cover and looks for quick routes into new chunks at your chosen Y level. It can cross dry caves and tunnels, move away from hostile mobs and climb back up after a fall. It switches tools and stops when it detects signs of a player build.

Open **Right Shift → Blatant → Basehunter** in Survival. Set **Target Y** and bring spare building blocks for the climb. Use **Search map** to adjust routing. Look for `[Basehunter] coverage` in `logs/latest.log` to compare new chunks and turns per minute. Falls and lava are still possible. Use automation only where permitted.

BlockESP uses the world seed to predict valuable ores in the Overworld only. See [BlockESP](docs/blockesp.md).

Download the built JAR from [Releases](https://github.com/NotRaindoots/donut-client/releases/latest). Requires Java 21+, Fabric Loader 0.18.4+ and Fabric API 0.141.4+1.21.11. To build from source, run `./gradlew build` (`gradlew.bat build` on Windows).

## License and credits

Original Donut code retains its [MIT notice](LICENSE). Spectre ports by **4ldenz** are **GPL-3.0-only**; Name Hider code is **CC0-1.0**; Geist and Inter fonts are **OFL-1.1**. See the [component notices](src/main/resources/licenses/) and [Inter font notice](src/main/resources/assets/donut/font/ofl.txt).
