# Road tessellation snapshots

Each input uses a 10×10 grass map with no water and `tessellate --seed=42`.
The linked JSON files provide vector road segments. The PNGs are manually
reviewed reference crops; their dimensions vary from 3×4 to 8×8 tiles.
`TessellateRoadSnapshotTest` ignores at least one surrounding tile layer
and compares the road silhouette in each reference at pixel resolution.
Grass artwork can vary between tiles without changing the road shape. The
test also rejects missing output tiles.

Through-road vectors continue into the ignored border on the eight compass
points. Road-end vectors stop within their crops so their caps can be checked.

## Straight and cardinal junctions

| Case | Captured output |
| --- | --- |
| [Horizontal road](straight_horizontal.json) | ![Horizontal road](straight_horizontal.png) |
| [Vertical road](straight_vertical.json) | ![Vertical road](straight_vertical.png) |
| [Horizontal and vertical crossroads](cardinal_crossroads.json) | ![Horizontal and vertical crossroads](cardinal_crossroads.png) |
| [T, no north arm](cardinal_t_no_north.json) | ![T, no north arm](cardinal_t_no_north.png) |
| [T, no east arm](cardinal_t_no_east.json) | ![T, no east arm](cardinal_t_no_east.png) |
| [T, no south arm](cardinal_t_no_south.json) | ![T, no south arm](cardinal_t_no_south.png) |
| [T, no west arm](cardinal_t_no_west.json) | ![T, no west arm](cardinal_t_no_west.png) |

## 45 degree junctions

| Case | Captured output |
| --- | --- |
| [Four diagonal arms](diagonal_crossroads.json) | ![Four diagonal arms](diagonal_crossroads.png) |
| [T, no northwest arm](diagonal_t_no_northwest.json) | ![T, no northwest arm](diagonal_t_no_northwest.png) |
| [T, no northeast arm](diagonal_t_no_northeast.json) | ![T, no northeast arm](diagonal_t_no_northeast.png) |
| [T, no northeast arm with southeast road one tile higher](diagonal_t_no_northeast2.json) | ![T, southeast road one tile higher](diagonal_t_no_northeast2.png) |
| [T, no southeast arm](diagonal_t_no_southeast.json) | ![T, no southeast arm](diagonal_t_no_southeast.png) |
| [T, no southwest arm](diagonal_t_no_southwest.json) | ![T, no southwest arm](diagonal_t_no_southwest.png) |
| [T, no southwest arm with northeast road one tile lower](diagonal_t_no_southwest2.json) | ![T, northeast road one tile lower](diagonal_t_no_southwest2.png) |
| [T, no southwest arm with a later south turn](diagonal_t_no_southwest_then_south.json) | ![T, with later south turn](diagonal_t_no_southwest_then_south.png) |
| [Southwest diagonal joining a raised northeast diagonal](diagonal_adjust_northeast.json) | ![Raised northeast diagonal](diagonal_adjust_northeast.png) |
| [Northwest diagonal joining an adjusted southeast diagonal](diagonal_adjust_southeast.json) | ![Adjusted southeast diagonal](diagonal_adjust_southeast.png) |
| [Northeast diagonal joining an adjusted southwest diagonal](diagonal_adjust_southwest.json) | ![Adjusted southwest diagonal](diagonal_adjust_southwest.png) |
| [Southeast diagonal joining an adjusted northwest diagonal](diagonal_adjust_northwest.json) | ![Adjusted northwest diagonal](diagonal_adjust_northwest.png) |
| [Northeast adjustment near a diagonal junction](diagonal_adjust_northeast_near_junction.json) | ![Northeast adjustment near a junction](diagonal_adjust_northeast_near_junction.png) |
| [Northeast adjustment near a diagonal junction with a straight continuation](diagonal_adjust_northeast_near_junction_straight.json) | ![Northeast adjustment with a straight continuation](diagonal_adjust_northeast_near_junction_straight.png) |
| [North facing corner, aligned arms (3×3 join)](diagonal_north_corner_aligned.json) | ![North facing corner, aligned arms](diagonal_north_corner_aligned.png) |
| [South facing corner](diagonal_south_corner.json) | ![South facing corner](diagonal_south_corner.png) |

## Uneven angle

| Case | Captured output |
| --- | --- |
| [Oblique branch into a vertical road](cardinal_oblique_t.json) | ![Oblique branch into a vertical road](cardinal_oblique_t.png) |

## Road ends

| Case | Captured output |
| --- | --- |
| [North-facing end](road_end_north.json) | ![North-facing end](road_end_north.png) |
| [East-facing end](road_end_east.json) | ![East-facing end](road_end_east.png) |
| [South-facing end](road_end_south.json) | ![South-facing end](road_end_south.png) |
| [West-facing end](road_end_west.json) | ![West-facing end](road_end_west.png) |
| [Northwest-facing end](road_end_northwest.json) | ![Northwest-facing end](road_end_northwest.png) |
| [Northeast-facing end](road_end_northeast.json) | ![Northeast-facing end](road_end_northeast.png) |
| [Southeast-facing end](road_end_southeast.json) | ![Southeast-facing end](road_end_southeast.png) |
| [Southwest-facing end](road_end_southwest.json) | ![Southwest-facing end](road_end_southwest.png) |
