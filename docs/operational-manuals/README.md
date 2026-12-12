# WarehouseOS operational manuals

The library has 18 SOP manuals and a linked index. The Python sources define the operating procedures and build all 19 PDFs in one pass. Use the files together so the index can open the companion manuals.

Capture screenshots from a new isolated synthetic training cluster using `windows-demo.py --local-training`. This mode uses the pinned Windows demo binaries and a reviewed frontend build. It binds only to loopback, uses fresh identities, skips the tunnel and public reviewer and stops the temporary services at the end. The protected run's `training-screenshots` directory contains the output. Stop the public demo before using its reserved loopback ports. Review every image before distributing it. [Training capture procedure](../deployment.md#capture-synthetic-training-evidence)

Build from the repository root with Python and ReportLab available in an isolated documentation environment.

```powershell
python .\docs\operational-manuals\build.py --output .\output\pdf `
    --screens <reviewed-screenshot-directory> --revision <tested-commit> --date '<YYYY-MM-DD> IST'
```

The builder labels missing captures in the matching screen reference. A capture label describes an actual application view. It does not substitute for executing or approving the operation shown. Use the role and permission matrix to select the right training grant before each practice exercise.
