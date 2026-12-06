# Map Maker

A standalone tool that generates a 2D height map using seeded fractal
noise. This map can then be used as a basis for a world map using future tooling.

Here is an example map:

![Example map](example_map.png)

Build from this directory:

    mvn package

## Help

Run the following for all options and defaults:

    java -jar target/map_maker.jar create --help 

## Create a Map

    java -jar target/map_maker.jar create --width 256 --height 256
        --output map

This writes two files:

1. `map.json`
2. `map.png` 

A height map and a PNG preview.

Use `--seed` to reproduce a map. If not provided a random seed will be
chosen.

## Simulate Erosion

The following command will take the output from a map generated above
and simulate erosion to create lakes and rivers:

    java -jar target/map_maker.jar erosion --input map.json --output eroded_map

This writes three files:

1. `eroded_map.json`
2. `eroded_map_water.json`
3. `eroded.map_png`

A height map; a binary matrix to indicate `1` for land and `0` for
water as rivers are not defined by their height as rivers may flow
from higher terrain to lower; and a PNG preview.
