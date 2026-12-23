# This folder is no longer served by the app

The browser viewer page now lives at `app/src/main/assets/www/` and is
served directly by the Android phone's embedded local web server
(`LocalWebServer.kt`) on port 2222.

This top-level `browser/` folder (the original laptop/Node.js-served copy)
is kept only for reference and is not used by the current build. It is safe
to delete.
