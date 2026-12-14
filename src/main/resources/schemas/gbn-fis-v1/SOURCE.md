# GBN-FIS profile version 1

The GBN-FIS notification profile the service maps its notifications to. Do not edit these files here: they are copied from the frozen set in the IUU-Fish-Architecture workspace (`schemas/gbn-fis-v1/`), which is built by `scripts/build_gbn_fis_v1.py` there. When the profile is published to `DEFRA/trade-imports-schemas`, copy the files from the merged commit instead and record the commit below.

| File | Use |
|---|---|
| `gbn-fis-v1.schema.json` | Checked on every save: the payload `GbnFisMapper` builds must be valid. |
| `gbn-fis-v1.submitted.schema.json` | The rules for submission. `GbnFisPayloadValidator.submittedViolations` applies them. |
| `defra-unvtd-canonical-core-v1.schema.json` | The canonical core the profile builds on, copied from `DEFRA/trade-imports-schemas` `main`. |
| `codelists/` | The values of every coded field (the profile types codes as open strings). |

| Item | Value |
|---|---|
| Source | IUU-Fish-Architecture `schemas/gbn-fis-v1/` (frozen 2026-12-14) |
| Central repository commit | Not yet published |
