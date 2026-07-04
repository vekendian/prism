# Void Prism Mod Pack Documentation

This document serves as the comprehensive guide to the structure and contents of Void Prism mod packs.

## 1. Overview and Mod Pack Structure

A Void Prism mod pack can be structured in two ways:
1. **As an unzipped directory:** Suitable for development.
2. **As a zipped file (`.zip`):** Suitable for distribution.

The structure is defined by a `manifest.json` at the root and a `packages/` directory containing the modified game assets.

### Mod Pack Layout

```text
<mod_pack_root>/
├── manifest.json   # Required: Metadata (id, name, version, etc.)
└── packages/       # Required: Contains modified game assets
    └── <game_package_name>/ # e.g., 'jeep', 'driver_premium'
        └── ...             # Asset hierarchy matching game structure
```

### Example: Cool Mod Pack

```text
CoolModPack/
├── manifest.json
└── packages/
    └── jeep/
        └── epic/
            └── jeep_evil_epic/
                ├── chassis.png
                ├── chassis_mask.png
                ├── icon.png
                └── icon_mask.png
```

---

## 2. Detailed Internal Contents

When examining the root of a mod pack (the contents inside the zipped file or unzipped directory), the following components constitute the mod structure:

### Root Components

| Directory | Description |
| :--- | :--- |
| `json/` | Contains game logic, vehicle definitions, and level data in JSON format. |
| `models/` | Contains 3D model assets (`.obj` and `.mtl` files) and associated textures. |
| `particles/` | Contains particle system definitions (`.plist`, `.json`, `.csb`) and textures. |
| `rube/` | Contains R.U.B.E. level/object files (`.rube`). |
| `shaders/` | Contains custom GLSL shaders (Vertex: `.vsh`, Fragment: `.fsh`). |
| `textures/` | Contains all image assets, textures, atlases, and effect sprites (`.png`). |
| `translations/` | Contains localization files (`.po`) for supporting different languages. |
| `ui/` | Contains UI definitions, primarily CocosStudio projects (`.csb`, `.csd`). |

### Detailed Sub-Component Breakdown

#### `json/`
- `json/objects/`: Definitions for game objects.
- `json/levels/`: Definitions for event or standard levels.
- `json/vehicles/`: Additional vehicle configuration files.

#### `textures/`
- `textures/cars/`: Vehicle-specific textures, often organized by car type and style (e.g., `cars/<car_name>/<style>/`).
- `textures/drivers/`: Driver character textures, organized by style (e.g., `drivers/<style>/<character_name>/`).
- `textures/objects/`: Textures for various game objects.
- `textures/effects/`: Specific texture assets used in particle effects.
- `textures/vehicle-assets/`: Accessory assets for vehicles (e.g., trailers, mudguards).

#### `ui/`
- `ui/cocosstudio/`: CocosStudio project files.
  - Sub-directories (e.g., `backgrounds/`, `elements/`, `tutorial/`) mirror the in-game UI structure and assets.

#### `models/`
- Organizes assets by game region or type (e.g., `models/arena/<arena_name>/`).
- Contains meshes (`.obj`) and material files (`.mtl`).

#### `rube/`
- Used for complex level design using the R.U.B.E. editor.
- Organized into `rube/levels/` and `rube/objects/`.

---

## 3. Component Examples Summary

- **Vehicles:** `packages/jeep/`
- **Drivers:** `packages/driver_premium/textures/drivers/premium/<character_name>/`
- **UI:** `packages/editor_uipath.zip/ui/cocosstudio/`
- **Events:** `packages/event_rocket.zip/json/levels/`

---
*Note: This documentation is maintained based on the project examples and known game asset structures.*
