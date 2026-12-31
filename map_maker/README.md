# Map Maker

A standalone tool that can generate a tiled map by first simulating
geography using fractal noise, running erosion simulation to add
rivers, and then adding roads to connect future places of interest,
and finally tessellating the output using a given set of tile
assets. This map can then be used as a basis for future customisation.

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
  `road_map.png`

The first file is an array of road segments. Each segment has a type and an
ordered list of `[x, y]` points joined by straight lines:

    [
      {"type": "primary", "points": [[10, 20], [11, 20], [12, 21]]},
      {"type": "secondary", "points": [[11, 20], [11, 19]]}
    ]

Types are `primary`, `secondary`, and `tertiary`. Segments may join another
segment at its start, end, or any point along it. All roads currently have the
same one-tile width; primary takes priority where segments overlap. Straight
stretches are stored by their endpoints. The preview
uses the input height map and water maps for terrain, draws
roads in brown, and shows primary, secondary, and tertiary nodes as same-colour
circles of radius 5, 3, and 1 tiles respectively. Roads drawn across
water are shown in this preview; tessellation currently stops roads at water.

Run `java -jar target/map_maker.jar paths --help` for available
options.

## Tessellate

To map the generated map data to tiles we first need to define our
tile data.

### Tile data

Input tile data should be specified in two files:

1. `tiles.png`
2. `tiles.json`

The `tiles.png` file contains the tiles written in a grid.

The `tiles.json` describtes the tiles in the PNG file. The
`tiles.json` consists of an array of tile objects, e.g.

```
[
  {
    index: 0,
    terrain: "grass",
    shape: "solid",
    connectors: "grass",
    is_background: true
  },
  {
    index: 4,
    terrain: ["grass", "road"],
    shape: "vertical",
    connectors: ["grass|2road", "road", "grass|2road", "grass"],
    is_background: true
  }, ...
]
```

Tiles can either be background tiles, or foreground tiles which have a
transparent background and are overlaid onto background tiles.

#### Background Tiles

Each background tile has:

* An `index` mapping the tile in the PNG file. Indices start at `0` in
  the top-left, increase from left to right, then continue on the next row.
  For a sheet with 6 columns, index `6` is the first tile of the second row.
* One or more terrain types defined below.
* A shape define below.
* One or four connectors that define which tiles can connect to which
  other. These are the connectors for the top, right, bottom & left
  edges respectively. Only tiles with matching connector strings can
  connect on that edge. The string values themselves are arbitrary and
  user-defined.
* `is_background` is set to `true`.

@todo An additional field could be available rotations to reduce the
number of tiles.

##### Terrains

The following terrain types are currently supported: `grass`, `road`, `water`.

##### Shape Types

The following shape types are currently supported:

###### Solid

`shape: solid`

    ⣿⣿⣿⣿
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿

###### Horizontal

`shape: horizontal`

When specifying the two terrains specify the terrain at the top first.

    ⣿⣿⣿⣿
    ⣿⣿⣿⣿
    ⢕⢕⢕⢕
    ⢕⢕⢕⢕

###### Vertical

`shape: vertical`

When specifying the terrains specify the terrain on the left first.

    ⣿⣿⢕⢕
    ⣿⣿⢕⢕
    ⣿⣿⢕⢕
    ⣿⣿⢕⢕

###### Small Rounded Corners

`shape: top-left-small-rounded-corner`

When specifying the terrains specify the majority terrain first
(i.e. the terrain that is having a bite taken out of it).

    ⠀⢀⣿⣿
    ⣤⣾⣿⣿
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿

`shape: top-right-small-rounded-corner`
`shape: bottom-left-small-rounded-corner`
`shape: bottom-right-small-rounded-corner`
`shape: bottom-left-and-top-right-small-rounded-corner`
`shape: top-left-and-bottom-right-small-rounded-corner`

###### Big Rounded Corners

When specifying the terrains specify the terrain that is having the
bite taken out of it first.

`shape: bottom-right-big-rounded-corner`

    ⣿⣿⣿⣿
    ⣿⣿⠟⠉
    ⣿⠏⠀⠀
    ⣿⠀⠀⠀

`shape: bottom-right-big-rounded-corner`
`shape: top-left-big-rounded-corner`
`shape: top-right-big-rounded-corner`

###### Vertical Concave Elbows

A tile that transitions from a vertical tile to a diagonal tile.
When specifying the terrains specify the terrain that is having the
bite taken out of it first.

`shape: top-left-vertical-concave-elbow'

    ⠀⠀⣿⣿
    ⠀⠀⣿⣿
    ⢀⣴⣿⣿
    ⣿⣿⣿⣿
    
`shape: top-right-vertical-concave-elbow'
`shape: bottom-left-vertical-concave-elbow'
`shape: bottom-right-vertical-concave-elbow'

###### Horizontal Concave Elbows

A tile that transitions from a horizontal tile to a diagonal tile.
When specifying the terrains specify the terrain that is having the
bite taken out of it first.

`shape: top-left-horizontal-concave-elbow'

    ⠀⠀⢀⣿
    ⠀ ⣴⣿
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿
  
`shape: top-right-horizontal-concave-elbow'
`shape: bottom-left-horizontal-concave-elbow'
`shape: bottom-right-horizontal-concave-elbow'

###### Vertical Convex Elbows

A tile that transitions from a vertical tile to a diagonal tile.
When specifying the terrains specify the terrain that is having the
bite taken out of it first.

`shape: top-left-vertical-convex-elbow'

    ⢕⢕⢀⣿
    ⢕⢕⣴⣿
    ⢕⢕⣿⣿
    ⢕⢕⣿⣿
    
`shape: top-right-vertical-convex-elbow'
`shape: bottom-left-vertical-convex-elbow'
`shape: bottom-right-vertical-convex-elbow'

###### Horizontal Convex Elbows

A tile that transitions from a horizontal tile to a diagonal tile.
When specifying the terrains specify the terrain that is having the
bite taken out of it first.

`shape: top-left-horizontal-convex-elbow'

    ⢕⢕⢕⢕
    ⢕⢕⢕⢕
    ⢀⣴⣿⣿
    ⣿⣿⣿⣿
 
`shape: top-right-horizontal-convex-elbow'
`shape: bottom-left-horizontal-convex-elbow'
`shape: bottom-right-horizontal-convex-elbow'

###### Diagonal Corners

When specifying the terrains specify the terrain that is having the
bite taken out of it first.

`shape: top-left-diagonal-corner`

    ⠀⣴⣿⣿
    ⣴⣿⣿⣿
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿

`shape: top-right-diagonal-corner'
`shape: bottom-left-diagonal-corner'
`shape: bottom-right-diagonal-corner'

Two shapes can have two corners taken out:

`shape: top-diagonal-corners'

    ⠀⣴⣦
    ⣴⣿⣿⣦
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿

`shape: bottom-diagonal-corners'

###### V-Nicks

Terrain shape that is almost a single terrain with a small v-nick
taken out of one side. This will connect to the `top-diagonal-corners`
or `bottom-diagonal-corners` tiles and is used to connect diagonal
tiles at intersections.

`shape: top-v-nick`

    ⣿⣦⣴⣿
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿
    ⣿⣿⣿⣿

`shape: bottom-v-nick`

###### Vs

Terrain shape that forms a pointed V in a single direction. This is
used for 90 degree bends in diagonal roads.

`shape: bottom-v`

     ⢀⡀
     ⣾⣷
    ⣴⣿⣿⣦
    ⣿⣿⣿⣿

`shape: top-v`
`shape: left-v`
`shape: right-v`

The joining edges use `road-∧-grass` for an upside-down V and
`road-∨-grass` for a V. The names are literal Unicode strings in
`tiles.json` and require no escaping.

#### Foreground Tiles

Each foreground tiles has:

* An `index` mapping the tile in the PNG file.
* An `object` field defining the name of the object that is
  overlaid. Current supported names are `tree-canopy-left`,
  `tree-canopy-right`, `tree-trunk-left`, and `tree-trunk-right`.
* A `connectors` field. These connect other foreground tiles and are
  not related to the background tile connectors. A value of `none`
  indicates that it does not connect to any specific tile.
* `is_background` is set to `false`.

### Running tessellation

You can run tessellation by running the following command:

Using the height map, vector road segments & water JSON files from the commands above,
along with the two other files specified above.

    java -jar target/map_maker.jar tessellate \
        --height-map eroded_map.json \
        --water-map eroded_map_water.json \
        --road-map road_map_roads.json \
        --tile-image ../src/main/resources/assets/tiles.png \
        --tile-metadata ../src/main/resources/assets/tiles.json \
        --output tiled_map

This writes two files:

   `tiled_map.json`
   `tiled_map.png`

The first file is a matrix of tile-index arrays into the tile image. Each
location initially contains one background index, for example `[18]`.
An index of `-1` indicates a missing tile and is rendered transparent in the
PNG. Missing tiles are listed in `<output>_missing_tiles.log`.

The second file is an image of the entire map written as a PNG.

Run `java -jar target/map_maker.jar tessellate --help` for available
options.

## Vegetate

To overlay vegetation (currently just trees) on the map data run the
following command:

    java -jar target/map_maker.jar vegetate \
        --tile-metadata tiles.json \
        --tiled-map tiled_map.json \
        --output vegetation_map

This writes two files: 

    `vegetation_map.json`
    `vegetation_map.png`

The command uses the four foreground tiles `tree-canopy-left`,
`tree-canopy-right`, `tree-trunk-left`, and `tree-trunk-right` to construct
2×2 trees.

Run `java -jar target/map_maker.jar vegetate --help` for available
options.
