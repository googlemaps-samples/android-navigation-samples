# Pickup walk-phase repro

Reproduces the red Navigation SDK destination pin seen in the rider app's pickup flow (parking, then walk to the restaurant).

Navigation SDK is pinned to 7.9.1 (`navigation-sample/gradle/libs.versions.toml`), same as the rider app. Sample demos that need SDK 8.x APIs were removed.

## Class map

Package `navigation-sample/app/src/main/java/com/example/navigationapidemo/pickuprepro`, mirroring the rider app (`reference/zrider-original/` holds the originals):

| Repro | Rider app |
| --- | --- |
| `PickupReproActivity` | `ReachPickupNavigationFragment` (same method names and flow) |
| `OrderFlowNavigationLayoutDelegate` | `OrderFlowNavigationLayoutDelegate` |
| `OrderFlowTopCardController` | `OrderFlowTopCardController` |
| `OrderFlowPathRenderer` | `OrderFlowPathRenderer` |
| `OrderFlowNavigationMapRenderer` | `OrderFlowNavigationMapRenderer` |
| `ReachPickupMarkerProvider` | `ReachPickupMarkerProvider` |
| `NavPhaseStore`, `WalkingDetector` | same classes |
| `ReproData`, `PickupSimulator` | order response models, simulated drive and walk |

## Differences

- Icons are emoji, not the rider app's icon font. Teal and blue colours are close approximations of the design tokens.
- The bottom sheet is a fixed compact sheet, not a draggable `BottomSheetBehavior`.
- No order data, geofences, tracking, map style or voice guidance.

## Run

Set `MAPS_API_KEY` in `navigation-sample/secrets.properties`, run the app, open `PickupReproActivity` from the menu.
