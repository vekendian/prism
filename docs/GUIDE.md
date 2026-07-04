# Void Prism Mod Pack Documentation

This document serves as the comprehensive guide to the structure and contents of Void Prism mod packs.

## 1. Overview and Mod Pack Structure

A Void Prism mod pack can be structured in two ways:
1. **As an unzipped directory:** Suitable for development.
2. **As a zipped file (`.zip`):** Suitable for distribution — pass the `.zip` path directly to `Prism.install()` or `Prism.validate()` and it's extracted automatically.

The structure is defined by a `manifest.json` at the root and a `package/` directory containing the modified game assets. The category folders (`json/`, `textures/`, `ui/`, etc. — see Section 2) sit directly inside `package/`.

### Mod Pack Layout

```text
<mod_pack_root>/
├── manifest.json     # Required: Metadata (id, name, version, etc.)
└── package/          # Required: Contains modified game assets
    └── ...            # Category folders directly (json/, textures/, ui/, etc.)
```

### Example: Cool Mod Pack

```text
CoolModPack/
├── manifest.json
└── package/
    └── textures/
        └── drivers/
            └── premium/
                └── jeep_evil_epic/
                    ├── chassis.png
                    ├── chassis_mask.png
                    ├── icon.png
                    └── icon_mask.png
```

---

## 2. Detailed Internal Contents

When examining the contents of a `package/`, the following components constitute the mod structure:

### Root Components

| Directory | Description |
| :--- | :--- |
| `elements/` | Loose standalone image assets (e.g. event logos). No subfolders observed — files sit directly here. |
| `json/` | Contains game logic, vehicle definitions, and level data in JSON format. |
| `models/` | Contains 3D model assets (`.obj` and `.mtl` files) and associated textures. |
| `music/` | Contains background music tracks, typically provided as both `.mp3` and `.ogg`. |
| `particles/` | Contains loose particle system definitions (`.plist`, `.json`) and effect textures (`.png`). **Not** where CocosStudio particle effects live — see `Particles/` below. |
| `Particles/` | **Capitalized**, and distinct from `particles/`. Contains per-vehicle CocosStudio particle effect files (`.csb`), organized by vehicle. Its contents are mirrored verbatim under `ui/cocosstudio/Particles/`. |
| `rube/` | Contains R.U.B.E. level/object files (`.rube`). |
| `shaders/` | Contains custom GLSL shaders (Vertex: `.vsh`, Fragment: `.fsh`). |
| `textures/` | Contains all image assets, textures, atlases, and effect sprites (`.png`). |
| `translations/` | Contains localization files (`.po`) for supporting different languages. |
| `ui/` | Contains UI definitions, primarily CocosStudio projects (`.csb`, `.csd`). |

**Standalone root-level files:** popup and notification assets (e.g. `fb_notification_popup.csb`, `InviteFriendsPopup.csb`, `save_now_popup.csb`, and various promo `.png` backgrounds) can also appear directly at the package root, outside any category folder.

### Detailed Sub-Component Breakdown

#### `json/`
- `json/objects/`: Definitions for game objects.
- `json/levels/`: Definitions for event or standard levels.
- `json/vehicles/`: Additional vehicle configuration files (e.g. `additional_vehicle_jeep.json`).
- Loose `.json` files can also sit directly in `json/` (e.g. `additional_customizations.json`, `additional_home_cosmetics.json`), not just inside a subfolder.

#### `textures/`
- `textures/cars/`: Vehicle-specific textures, often organized by car type and style (e.g., `cars/<car_name>/<style>/`).
- `textures/drivers/`: Driver character textures, organized by style (e.g., `drivers/<style>/<character_name>/`).
- `textures/objects/`: Textures for various game objects.
- `textures/effects/`: Specific texture assets used in particle effects.
- `textures/vehicle-assets/`: Accessory assets for vehicles (e.g., trailers, mudguards, tires — organized by wheel count, e.g. `2wheel/`, `4wheel/`).
- `textures/props/`: Environment prop textures (e.g. arena decorations).
- `textures/home/`: Garage/home-screen textures.
- `textures/parallaxes/`: Background parallax layer textures.
- `textures/sky/`: Skybox textures.

#### `ui/`
- `ui/cocosstudio/`: CocosStudio project files. This is the only direct child of `ui/`.
  - Observed sub-directories include: `backgrounds/`, `buttons/`, `editor/`, `elements/`, `IAP/`, `Particles/`, `seasonal/`, `teams/`, `tutorial/`.
  - Loose `.csb` files (e.g. popup layouts) can also sit directly in `ui/cocosstudio/`, not just inside a subfolder.

#### `models/`
- Organizes assets by game region or type (e.g., `models/arena/<arena_name>/`). Only arena-related models have been observed so far, but the pattern should generalize to other regions/types.
- Contains meshes (`.obj`) and material files (`.mtl`), plus their texture atlases.

#### `particles/` (lowercase)
- Loose particle definitions and textures, either directly in `particles/` (e.g. `smoke_dense.plist`, `exhaust_smoke2.png`) or grouped under a named subfolder (e.g. `particles/rocket/` containing `explosion.plist`, `explosion_system.json`, `texture.png`).
- Does not contain `.csb` files — those live in `Particles/` (capitalized), described below.

#### `Particles/` (capitalized)
- CocosStudio particle effects for vehicles, organized as `Particles/cars/<vehicle_type>/<tier>/<skin_name>/*.csb` (tier is often `premium` or `mythic`, but can be absent).
- This exact subtree is duplicated under `ui/cocosstudio/Particles/` — keep both in sync if editing by hand.

#### `rube/`
- Used for complex level design using the R.U.B.E. editor.
- Organized into `rube/levels/`, `rube/objects/`, and `rube/vehicles/`.
- Loose `.rube` files can also sit directly in `rube/` (e.g. `water_run_blocks.rube`).

#### `music/`
- Named subfolders per theme (e.g. `music/halloween/`, `music/xmas/`, `music/nikita/`), each typically containing the same track as both `bgm_garage.mp3` and `bgm_garage.ogg`.

---

## 3. Component Examples Summary

- **Vehicles:** `package/json/vehicles/`
- **Drivers:** `package/textures/drivers/premium/<character_name>/`
- **UI:** `package/ui/cocosstudio/`
- **Events:** `package/json/levels/`
- **Vehicle particle effects:** `package/Particles/cars/<vehicle_type>/<tier>/<skin_name>/`

---
*Note: This documentation is maintained based on the project examples and known game asset structures.*
