#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
python license-api/commercial/v13-staged/test_project_registry.py -v
python license-api/commercial/v13-staged/test_0006.py -v
python license-api/commercial/v13-staged/test_0007.py -v
python license-api/commercial/v13-staged/test_0008.py -v
node --test license-api/commercial/test/*.test.mjs license-api/commercial/v13-staged/*.test.mjs
for f in license-api/commercial/v13-staged/*.mjs; do node --check "$f"; done
node --input-type=module -e 'import {assets} from "./license-api/commercial/v13-staged/project-admin-assets.mjs"; import {Script} from "node:vm"; new Script(assets["/admin/v2/app.js"][1]); console.log("Dashboard JS syntax checked (not browser acceptance)");'
