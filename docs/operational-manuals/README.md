# WarehouseOS operational manuals

The library has 18 SOP manuals and a linked index. The Python sources define the operating procedures and build all 19 PDFs in one pass. Use the files together so the index can open the companion manuals.

Capture screenshots only from the isolated synthetic demo. Start a stopped demo with `start-public-demo.ps1 -Provider ngrok -CaptureTraining` and use the run's protected `training-screenshots` directory as the input. Review every image before distributing it. The screenshot collector uses the temporary synthetic operator and never includes the public login or credential form.

Build from the repository root with Python and ReportLab available in an isolated documentation environment.

```powershell
python .\docs\operational-manuals\build.py --output .\output\pdf `
    --screens <reviewed-screenshot-directory> --revision <tested-commit> --date '<YYYY-MM-DD> IST'
```

The builder labels missing captures in the matching screen reference. A capture label describes an actual application view. It does not substitute for executing or approving the operation shown. Use the role and permission matrix to select the right training grant before each practice exercise.
