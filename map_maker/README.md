# Map Maker

A standalone tool that generates a 2D height map using seeded fractal
noise. The output is a JSON array of height rows and a
one-pixel-per-tile PNG preview. This map can then be used as a basis
for a world map using future tooling.

Here is an example map:

![Example Map!](/exaple_map.png)

Build from this directory:

    mvn package

Create a map:

    java -jar target/map_maker.jar create --width 256 --height 256

This writes `map.json` and `map.png` in the current directory. Give `--output`
a different base path to change both names, and use `--seed` to reproduce a map.
When no seed is supplied, the tool prints the random seed it chose. Existing
output files are overwritten. The island usually leaves water near the edges.
The generator forms one broad central island with an irregular coastline, then
uses fBm to add elevation detail. The coastline can vary by seed.
The current implementation supports up to 16 million cells per map.

Run `java -jar target/map_maker.jar create --help` for all options and defaults.
