# Gujarat University Campus — Pickup Location Directory & Verification Plan

**Document Status:** Planning, Preliminary Map Estimates & Field Verification Reference (`0 FIELD_VERIFIED`, `10 MAP_ESTIMATED`, `0 UNVERIFIED`)  
**Target Campus:** Gujarat University Campus, Navrangpura, Ahmedabad, Gujarat, India  
**Branch:** `feature/location-services`  
**Scope:** Documentation only. No coordinates from earlier mock zones (`CampusLocationHelper.CAMPUS_ZONES`) are reused or assumed accurate.

---

## 1. Verification Status Definitions

| Status | Meaning | Distance / Production Usage Rule |
| :--- | :--- | :--- |
| **`UNVERIFIED`** | No reliable coordinate reference exists yet (`Latitude: PENDING`, `Longitude: PENDING`). | **Cannot** be used for coordinate distance calculations; must never silently default to `0.0`, campus-center, or another building. |
| **`MAP_ESTIMATED`** | Preliminary coordinate identified through online mapping, official PDFs, geotagged photographs, or third-party geographic listings. Represents a **building-level reference or photograph viewpoint**, **not** a confirmed physical pickup entrance. | Preliminary estimate only; must be clearly distinguished from `FIELD_VERIFIED` and **must be replaceable** by future on-site GPS verification. |
| **`FIELD_VERIFIED`** | Physically measured on-site with an Android phone at the exact public entrance or accessible outdoor meeting point, with GPS horizontal accuracy and verification date recorded. | Approved for production entrance-level distance calculations. *(None verified yet.)* |

---

## 2. Architectural Principles & Rules

All future location directory, model, repository, and UI work in BorrowBuddy must adhere to the following rules:

1. **Single Source of Truth:** The campus pickup location directory will serve as the single canonical source of truth across listing creation, item cards, search/filter bottom sheets, and exchange handovers.
2. **Stable Location IDs:** Every pickup location must have a unique, immutable, campus-scoped ID (e.g., `GU_*`). Display names may be refined without breaking stored references in `items` or `exchanges`.
3. **Separation of Display Name & Coordinates:** Display names (such as `"KS School — Main Entrance"`) and runtime distance formatting (`"350 m"`, `"1.2 km"`) must remain strictly separate from geographic coordinates (`latitude`, `longitude`) and verification metadata.
4. **Building-Level Estimates vs. Entrance-Level Coordinates:** Online `MAP_ESTIMATED` values (building centroids or photograph viewpoints) must always remain visibly tagged with their source and limitation and be kept distinct from `FIELD_VERIFIED` entrance coordinates. Future physical measurements must cleanly supersede `MAP_ESTIMATED` values.
5. **No Silent Fallbacks:** Unknown, missing, custom, or unverified locations (`PENDING` / `UNVERIFIED`) must **never** silently fall back to `(0.0, 0.0)`, campus-center coordinates, KS School / IMBA Block, or any other default building. When coordinates are missing, distance/radius matching must explicitly treat the distance as unknown/unavailable.
6. **Multi-Campus Extensibility:** Location IDs and schema design must allow adding future university campuses (e.g., via a `campusId` field or campus-prefixed identifiers) without structural rewrites.
7. **Device GPS vs. Item Pickup Location Separation:** A student's transient foreground device GPS location and an item's designated campus pickup spot are distinct concepts and must never be conflated.
8. **No Persistent Student GPS in Firestore:** Real-time or continuously updated student device GPS coordinates must remain transient in device memory and must **never** be stored in Firestore (`users` or `public_profiles`) as permanent profile data.

---

## 3. Official Campus & Facility Reference Links

* **Gujarat University Campus Map:** https://www.gujaratuniversity.ac.in/University/map
* **NRS Lab Facility Page:** https://www.gujaratuniversity.ac.in/Facilities/NRSLab
* **University Canteen Facility Page:** https://www.gujaratuniversity.ac.in/Facilities/canteen
* **Rollwala Computer Centre Page:** https://www.gujaratuniversity.ac.in/University/ComputerCentre

---

## 4. Phase 1 — Initial Implementation Candidates

### 1. KS School — Main Entrance
* **Location ID:** `GU_KS_SCHOOL_MAIN_ENTRANCE`
* **Canonical Display Name:** `KS School — Main Entrance`
* **Location Category:** `ACADEMIC_BUILDING`
* **Exact Physical Pickup Point to Verify:** Exterior public pedestrian entrance / main threshold area outside KS School of Business Management *(exact spot to be confirmed on-site)*.
* **Latitude:** `23.036473`
* **Longitude:** `72.548051`
* **Coordinate Source:** https://mapcarta.com/W376974757 (OpenStreetMap building polygon `way/376974757` — *K. S. School of Business Management and Computer Application*: https://www.openstreetmap.org/way/376974757)
* **Limitation:** Building-level reference (mapped building polygon centroid), **not** a confirmed physical main pedestrian entrance.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Preliminary `MAP_ESTIMATED` reference from Mapcarta / OpenStreetMap (`way/376974757`). Replace with on-site GPS verification standing outdoors at the publicly accessible main entrance where students from any department can meet cleanly. Do not reuse prior mock coordinates.

---

### 2. Gujarat University Central Library — Main Entrance
* **Location ID:** `GU_CENTRAL_LIBRARY_MAIN_ENTRANCE`
* **Canonical Display Name:** `Gujarat University Central Library — Main Entrance`
* **Location Category:** `LIBRARY`
* **Exact Physical Pickup Point to Verify:** Exterior public entrance / main steps plaza outside the Gujarat University Central Library *(exact entrance point still requires on-site confirmation)*.
* **Latitude:** `23.0382715`
* **Longitude:** `72.5478508`
* **Source:** https://www.latlong.net/poi/gujarat-university-library-518142
* **Limitation:** Building-level reference, not confirmed entrance.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Preliminary online POI reference only. During physical verification, stand outdoors at the actual public library entry doors/steps rather than inside the building or at the roof center, and replace these coordinates when `FIELD_VERIFIED`.

---

### 3. University Canteen — Public Entrance
* **Location ID:** `GU_CANTEEN_PUBLIC_ENTRANCE`
* **Canonical Display Name:** `University Canteen — Public Entrance`
* **Location Category:** `CANTEEN_COMMONS`
* **Exact Physical Pickup Point to Verify:** Publicly accessible entrance / open frontage outside the main University Canteen *(exact spot to be confirmed on-site)*.
* **Latitude:** `23.037599`
* **Longitude:** `72.546883`
* **Coordinate Source:** User-selected Google Maps coordinates (official facility page: https://www.gujaratuniversity.ac.in/Facilities/canteen).
* **Limitation:** Approximate building / nearby meeting-point estimate from Google Maps; exact physical public entrance threshold still requires on-site verification.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Preliminary `MAP_ESTIMATED` reference selected on Google Maps. During physical verification, confirm the primary University Canteen open-air public entrance and replace these coordinates when `FIELD_VERIFIED`. Do not invent GPS accuracy or mark `FIELD_VERIFIED` prior to physical survey.

---

### 4. Clock Building — Accessible Public Meeting Point
* **Location ID:** `GU_CLOCK_BUILDING_MEETING_POINT`
* **Canonical Display Name:** `Clock Building — Accessible Public Meeting Point`
* **Location Category:** `LANDMARK_MEETING_POINT`
* **Exact Physical Pickup Point to Verify:** Open, publicly accessible pedestrian meeting point adjacent to the Clock Building / Clock Tower *(exact accessible meeting point still requires on-site confirmation)*.
* **Latitude:** `23.035748`
* **Longitude:** `72.546082`
* **Source:** https://iqac.gujaratuniversity.ac.in/Downloads/Environmental%20Audit%20Report%202022-23.pdf
* **Source Context:** GPS-tagged photograph of the university Clock Building.
* **Limitation:** Photograph viewpoint, not confirmed public meeting point.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Derived from a GPS-tagged photograph in the university Environmental Audit Report (camera viewpoint, not necessarily the pedestrian pickup spot). During physical verification, capture coordinates at an unambiguous outdoor meeting spot clear of overhanging arches and replace when `FIELD_VERIFIED`.

---

### 5. Gujarat University — Main Gate
* **Location ID:** `GU_MAIN_GATE`
* **Canonical Display Name:** `Gujarat University — Main Gate`
* **Location Category:** `CAMPUS_GATE`
* **Exact Physical Pickup Point to Verify:** Safe pedestrian meeting area just inside the primary Gujarat University Main Gate *(exact gate and safe roadside-clear point to be confirmed on-site)*.
* **Latitude:** `23.036313`
* **Longitude:** `72.548543`
* **Coordinate Source:** User-selected Google Maps coordinates (official campus map reference: https://www.gujaratuniversity.ac.in/University/map).
* **Limitation:** Approximate gate / nearby meeting-point estimate from Google Maps; exact safe pedestrian spot inside the Main Gate still requires on-site verification.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Preliminary `MAP_ESTIMATED` reference selected on Google Maps. During physical verification, identify the official Main Gate used by students, capture the GPS fix at a safe pedestrian spot inside the gate away from vehicle traffic, and replace these coordinates when `FIELD_VERIFIED`.

---

## 5. Phase 2 — Planned Expansion Candidates

### 6. NRS Lab
* **Location ID:** `GU_NRS_LAB`
* **Canonical Display Name:** `NRS Lab`
* **Location Category:** `ACADEMIC_BUILDING`
* **Exact Physical Pickup Point to Verify:** Public exterior entrance / accessible meeting doorway outside NRS Lab *(exact building name, access rules, and entrance point to be confirmed on-site)*.
* **Latitude:** `23.037261`
* **Longitude:** `72.547471`
* **Coordinate Source:** User-selected Google Maps coordinates (official facility page: https://www.gujaratuniversity.ac.in/Facilities/NRSLab).
* **Limitation:** Approximate building / nearby meeting-point estimate from Google Maps; exact exterior public doorway and access rules still require on-site verification.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Preliminary `MAP_ESTIMATED` reference selected on Google Maps. During physical verification, confirm public student accessibility outside the entrance without lab-only access restrictions and replace these coordinates when `FIELD_VERIFIED`.

---

### 7. Psychology Department
* **Location ID:** `GU_PSYCHOLOGY_DEPT`
* **Canonical Display Name:** `Psychology Department`
* **Location Category:** `ACADEMIC_BUILDING`
* **Exact Physical Pickup Point to Verify:** Main exterior public entrance outside the Department of Psychology *(exact spot to be confirmed on-site)*.
* **Latitude:** `23.036924`
* **Longitude:** `72.548123`
* **Coordinate Source:** User-selected Google Maps coordinates (official reference: https://www.gujaratuniversity.ac.in/details/13).
* **Limitation:** Approximate building / nearby meeting-point estimate from Google Maps; exact visiting-student exterior entrance still requires on-site verification.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Preliminary `MAP_ESTIMATED` reference selected on Google Maps. During physical verification, capture coordinates outdoors at the visiting-student entrance rather than inside departmental hallways and replace these coordinates when `FIELD_VERIFIED`.

---

### 8. BK School of Business Management — Old Building
* **Location ID:** `GU_BK_SCHOOL_OLD_BLDG`
* **Canonical Display Name:** `BK School of Business Management — Old Building`
* **Location Category:** `ACADEMIC_BUILDING`
* **Exact Physical Pickup Point to Verify:** Main exterior public entrance of the B.K. School of Business Management Old Building *(exact old-building entrance still requires on-site confirmation, distinct from any newer wing/building)*.
* **Latitude:** `23.03605125`
* **Longitude:** `72.5480025715048`
* **Source:** https://www.coordinatesfinder.com/coordinates/488118-b-k-school-of-business-management
* **Limitation:** Third-party building coordinate; exact old-building entrance still requires confirmation.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Third-party building reference only. During physical verification, check building signage to confirm you are at the **Old Building** public entrance (not another B.K. School wing) and replace these coordinates when `FIELD_VERIFIED`.

---

### 9. School of Languages / Bhasha Bhavan
* **Location ID:** `GU_BHASHA_BHAVAN`
* **Canonical Display Name:** `School of Languages / Bhasha Bhavan`
* **Location Category:** `ACADEMIC_BUILDING`
* **Exact Physical Pickup Point to Verify:** Main public exterior entrance of School of Languages / Bhasha Bhavan *(exact entrance still requires on-site confirmation)*.
* **Latitude:** `23.037778`
* **Longitude:** `72.548333`
* **Source:** https://commons.wikimedia.org/wiki/File:School_of_Languages_in_Gujarat_University_Ahmedabad.jpg
* **Source Context:** Geotagged photograph viewpoint.
* **Limitation:** Photograph viewpoint, not confirmed building entrance.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Derived from a Wikimedia Commons geotagged photograph (camera viewpoint, not necessarily the doorway). During physical verification, stand outdoors at the primary public entrance recognizable to students and replace these coordinates when `FIELD_VERIFIED`.

---

### 10. Rollwala Computer Centre
* **Location ID:** `GU_ROLLWALA_CC`
* **Canonical Display Name:** `Rollwala Computer Centre`
* **Location Category:** `ACADEMIC_BUILDING`
* **Exact Physical Pickup Point to Verify:** Main public exterior entrance outside Rollwala Computer Centre *(exact spot to be confirmed on-site)*.
* **Latitude:** `23.035700`
* **Longitude:** `72.545598`
* **Coordinate Source:** User-selected Google Maps coordinates (official reference: https://www.gujaratuniversity.ac.in/University/ComputerCentre).
* **Limitation:** Approximate building / nearby meeting-point estimate from Google Maps; exact main entrance threshold still requires on-site verification.
* **GPS Accuracy:** `PENDING`
* **Verification Date:** `PENDING`
* **Verification Status:** `MAP_ESTIMATED`
* **Notes & Identification Guidance:** Preliminary `MAP_ESTIMATED` reference selected on Google Maps. During physical verification, stand outdoors at the main entrance threshold away from metal awnings/walls and replace these coordinates when `FIELD_VERIFIED`.

---

## 6. Coordinate & Verification Status Summary Table

| Phase | Location ID | Canonical Display Name | Category | Latitude | Longitude | Source / Limitation | GPS Accuracy | Verification Date | Status |
| :---: | :--- | :--- | :--- | :---: | :---: | :--- | :---: | :---: | :---: |
| 1 | `GU_KS_SCHOOL_MAIN_ENTRANCE` | KS School — Main Entrance | `ACADEMIC_BUILDING` | `23.036473` | `72.548051` | [Mapcarta](https://mapcarta.com/W376974757) / [OSM way/376974757](https://www.openstreetmap.org/way/376974757) — Building-level reference, not confirmed entrance | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 1 | `GU_CENTRAL_LIBRARY_MAIN_ENTRANCE` | Gujarat University Central Library — Main Entrance | `LIBRARY` | `23.0382715` | `72.5478508` | [latlong.net](https://www.latlong.net/poi/gujarat-university-library-518142) — Building-level reference, not confirmed entrance | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 1 | `GU_CANTEEN_PUBLIC_ENTRANCE` | University Canteen — Public Entrance | `CANTEEN_COMMONS` | `23.037599` | `72.546883` | User-selected Google Maps coordinates — Approximate building / nearby meeting-point estimate, not confirmed entrance ([Official page](https://www.gujaratuniversity.ac.in/Facilities/canteen)) | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 1 | `GU_CLOCK_BUILDING_MEETING_POINT` | Clock Building — Accessible Public Meeting Point | `LANDMARK_MEETING_POINT` | `23.035748` | `72.546082` | [GU Env. Audit 2022-23 PDF](https://iqac.gujaratuniversity.ac.in/Downloads/Environmental%20Audit%20Report%202022-23.pdf) — Photo viewpoint, not confirmed meeting point | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 1 | `GU_MAIN_GATE` | Gujarat University — Main Gate | `CAMPUS_GATE` | `23.036313` | `72.548543` | User-selected Google Maps coordinates — Approximate gate / nearby meeting-point estimate, not field-verified ([Campus map](https://www.gujaratuniversity.ac.in/University/map)) | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 2 | `GU_NRS_LAB` | NRS Lab | `ACADEMIC_BUILDING` | `23.037261` | `72.547471` | User-selected Google Maps coordinates — Approximate building / nearby meeting-point estimate, not confirmed entrance ([Official page](https://www.gujaratuniversity.ac.in/Facilities/NRSLab)) | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 2 | `GU_PSYCHOLOGY_DEPT` | Psychology Department | `ACADEMIC_BUILDING` | `23.036924` | `72.548123` | User-selected Google Maps coordinates — Approximate building / nearby meeting-point estimate, not confirmed entrance ([Official page](https://www.gujaratuniversity.ac.in/details/13)) | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 2 | `GU_BK_SCHOOL_OLD_BLDG` | BK School of Business Management — Old Building | `ACADEMIC_BUILDING` | `23.03605125` | `72.5480025715048` | [coordinatesfinder.com](https://www.coordinatesfinder.com/coordinates/488118-b-k-school-of-business-management) — Third-party building coord; old-building entrance unconfirmed | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 2 | `GU_BHASHA_BHAVAN` | School of Languages / Bhasha Bhavan | `ACADEMIC_BUILDING` | `23.037778` | `72.548333` | [Wikimedia Commons](https://commons.wikimedia.org/wiki/File:School_of_Languages_in_Gujarat_University_Ahmedabad.jpg) — Photo viewpoint, not confirmed entrance | `PENDING` | `PENDING` | `MAP_ESTIMATED` |
| 2 | `GU_ROLLWALA_CC` | Rollwala Computer Centre | `ACADEMIC_BUILDING` | `23.035700` | `72.545598` | User-selected Google Maps coordinates — Approximate building / nearby meeting-point estimate, not confirmed entrance ([Official page](https://www.gujaratuniversity.ac.in/University/ComputerCentre)) | `PENDING` | `PENDING` | `MAP_ESTIMATED` |

---

## 7. On-Site Coordinate Verification Instructions (Android Phone)

Follow this procedure when physically visiting each candidate spot on the Gujarat University campus to promote locations from `UNVERIFIED` / `MAP_ESTIMATED` to `FIELD_VERIFIED`:

### Preparation
1. Ensure **Location Services** and **High Accuracy** (GPS + Wi-Fi/Mobile network scanning) are enabled on the Android phone.
2. Disable any mock-location developer apps so readings come strictly from real device sensors.
3. Bring a GPS diagnostic tool (such as Android's `FusedLocationProviderClient` reading, Google Maps coordinate drop, or a standard GPS status app that displays **latitude, longitude, and horizontal accuracy in meters**).

### At Each Pickup Location
1. **Stand at the Exact Meeting Point (Not Building Center):**
   * Walk physically to the **actual public entrance or agreed outdoor meeting point** where two students can safely hand over an item.
   * **Do NOT use a building's approximate rooftop/map center**, and do **not** take readings from indoors or deep under covered walkways.
2. **Wait for GPS Stabilization:**
   * Hold the phone outdoors with unobstructed sky view for **20–30 seconds** until horizontal GPS accuracy settles.
   * Target an accuracy reading of **≤ 10 m** (or at worst **≤ 15 m**). If accuracy is worse than `20 m`, step slightly away from thick concrete walls/trees and wait for a fresh lock.
3. **Cross-Check Consistency:**
   * Observe 2–3 consecutive fixes a few seconds apart (or re-toggle the fix) to verify coordinates do not jump significantly.
4. **Record Exact Values & Replace Preliminary Estimates:**
   * **Latitude & Longitude:** Record to at least **6 decimal places** (e.g., `XX.XXXXXX`, `XX.XXXXXX` — ~0.11 m precision).
   * **GPS Accuracy:** Record the reported horizontal accuracy in meters (e.g., `±6.5 m`).
   * **Verification Date:** Record the ISO date (`YYYY-MM-DD`).
   * **Notes:** Record concise visual landmark notes (e.g., *"Exterior steps on the north-facing entrance beside the notice board"*) so BorrowBuddy students know exactly where to stand.
5. **Update Status:**
   * Only after physical verification and recording of latitude, longitude, accuracy, and date may a location's status be promoted to `FIELD_VERIFIED`, replacing any earlier `MAP_ESTIMATED` values.
