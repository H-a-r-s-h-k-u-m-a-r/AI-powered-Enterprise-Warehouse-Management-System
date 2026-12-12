# Rebuild the WarehouseOS submission

Use Python with ReportLab, Pillow and pypdf, the Poppler renderer, and the presentation authoring runtime. Keep generated validation logs and intermediate renders in an ignored working directory. Build from the repository root.

1. Use the [isolated V79 training procedure](../deployment.md#capture-synthetic-training-evidence) to obtain reviewed images and catalog metadata. The metadata input is the JSON in the protected run's `training-schema.log`. It contains relations, constraint definitions and index definitions. Keep the runtime directory, credentials and database separate.
2. Supply a directory of reviewed PNGs, including the three newly verified screens, to both PDF builders. The [operational manual procedure](../operational-manuals/README.md) lists the SOP command.
3. Run `python docs/submission/build.py --schema <catalog-json> --reviewed-screens <screenshot-directory> --revision <verified-revision>`. The source and generated material stay at their existing output paths.
4. Run `node docs/submission/slides.mjs <runtime-node-modules> <presentation-authoring-skill-dir> <python-executable> <ignored-slide-render-directory>`. The result is editable in PowerPoint. The speaker notes are in the PPTX.
5. Run `python docs/submission/verify.py --slides <ignored-slide-render-directory> --rendered <ignored-pdf-render-directory> --poppler <pdftoppm-executable> --zip` to produce the presentation PDF from the verified slide renders with a selectable text layer, render PDFs, check links and text, verify the 20-slide deck and package the allowlisted deliverables. Review the output renders and scans before publishing the ZIP.
