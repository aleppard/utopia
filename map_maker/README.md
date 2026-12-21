# Map Maker

A standalone tool that generates a 2D height map using seeded fractal
noise. This map can then be used as a basis for a basic initial world
map using  future tooling.

Here is an example map:

![Example map](example_map.png)

Build from this directory:

    mvn package

## Help

Run the following for all options and defaults:

    java -jar target/map_maker.jar --help 

## Create a Map

    java -jar target/map_maker.jar create --width 256 --height 256 --output map

This writes two files:

1. `map.json`
2. `map.png` 

A height map and a PNG preview.

Use `--seed` to reproduce a map. If not provided a random seed will be
chosen.

Run `java -jar target/map_maker.jar create --help` for available 
options.

## Simulate Erosion

The following command will take the output from a map generated above
and simulate erosion to create lakes and rivers:

    java -jar target/map_maker.jar erosion --input map.json --output eroded_map

This writes three files:

1. `eroded_map.json`
2. `eroded_map_water.json`
3. `eroded_map.png`

The first is a height map, the second a binary matrix which indicate
`1` for land and `0` for water as rivers are not defined by their
height as  rivers may flow from higher terrain to lower; the third a PNG preview.

Run `java -jar target/map_maker.jar erosion --help` for available 
options.

## Add Roads and Paths

Using the height and water JSON files from the erosion command above:

    java -jar target/map_maker.jar paths \
        --height-map eroded_map.json \
        --water-map eroded_map_water.json \
        --output road_map

This writes two files:

  `road_map_roads.json`
  `road_map.png`. 

The first file is matrix of the road locations:

  `0` no road
  `1` primary road,
  `2` secondary road
  `3` tertiary paths 
  
Wider or more important roads keep their value where routes
overlap. The preview uses the input height map and water maps for terrain, draws
roads in brown, and shows primary, secondary, and tertiary nodes as same-colour
circles of radius 5, 3, and 1 tiles respectively. Roads drawn across
water will become bridges.

Run `java -jar target/map_maker.jar paths --help` for available 
options.
