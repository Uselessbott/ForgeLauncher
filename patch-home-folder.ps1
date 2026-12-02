# Run from the project root (the folder that contains .\app\)
$path = ".\app\src\main\java\dev\forge\launcher\ui\HomeScreen.kt"

$oldBlock = @'
    // Keep the local folder order in sync and remove folders that no longer hold
    // anything.
    //
    // Folders are deliberately *not* disbanded when they drop to a single child.
    // That "move the last child out and delete the folder" path lost the child:
    // the move targeted the folder's own cell, the engine folded the child back
    // into its own folder, and the following `home.remove_item` then deleted the
    // folder together with that child. A one-app folder simply stays a folder now.
    LaunchedEffect(
        snapshot.homeItems.mapNotNull { item ->
            if (item.isFolder) "${item.id}:${snapshot.childrenOf(item.id).size}" else null
        }.sorted(),
        controller.active,
    ) {
        if (controller.active) return@LaunchedEffect
        snapshot.homeItems.filter { it.isFolder }.forEach { folder ->
            if (snapshot.childrenOf(folder.id).isEmpty()) {
                runCatching {
                    ForgeRepo.removeHomeItem(folder.id)
                    HomeFolderLabels.remove(context, folder.id)
                    FolderOrder.clear(context, folder.id)
                }.onFailure {
                    android.util.Log.e(TAG, "remove empty folder ${folder.id} failed", it)
                }
            }
        }
    }
'@

$newBlock = @'
    // Keep the local folder order in sync, remove folders that no longer hold
    // anything, and dissolve a folder that has dropped to a single child so
    // that the last remaining app is placed on the home screen on its own.
    LaunchedEffect(
        snapshot.homeItems.mapNotNull { item ->
            if (item.isFolder) "${item.id}:${snapshot.childrenOf(item.id).size}" else null
        }.sorted(),
        controller.active,
    ) {
        if (controller.active) return@LaunchedEffect
        // Give a just-finished drag-drop time to propagate through the engine
        // before deciding a folder is "down to one child". Without this wait,
        // the effect can fire on stale state right after a drag ends and
        // dissolve a folder that was about to receive a new member.
        delay(200)

        snapshot.homeItems.filter { it.isFolder }.forEach { folder ->
            val children = snapshot.childrenOf(folder.id)
            when {
                children.isEmpty() -> {
                    runCatching {
                        ForgeRepo.removeHomeItem(folder.id)
                        HomeFolderLabels.remove(context, folder.id)
                        FolderOrder.clear(context, folder.id)
                    }.onFailure {
                        android.util.Log.e(TAG, "remove empty folder ${folder.id} failed", it)
                    }
                }
                children.size == 1 -> {
                    val packageName = children.first().packageName ?: return@forEach
                    runCatching {
                        // The engine deletes a folder AND its children together.
                        // The previous "move the last child out, then delete the
                        // folder" path folded the child back into its own folder
                        // and lost the app. So dissolve the other way round:
                        // remove the folder (which also removes its single
                        // child), then add the package back as a fresh top-level
                        // shortcut. All per-package state — icon, label — is
                        // keyed by package name and survives the round-trip.
                        ForgeRepo.removeHomeItem(folder.id)
                        ForgeRepo.addHomeItem(folder.pageId, packageName = packageName)
                        HomeFolderLabels.remove(context, folder.id)
                        FolderOrder.clear(context, folder.id)
                    }.onFailure {
                        android.util.Log.e(TAG, "dissolve folder ${folder.id} failed", it)
                    }
                }
            }
        }
    }
'@

if (-not (Test-Path $path)) {
    Write-Host "ERROR: $path not found. Run this from the project root." -ForegroundColor Red
    exit 1
}

$text = Get-Content -Path $path -Raw

# Normalise line endings only for matching; remember the file's own flavour so
# it is written back exactly as before.
$lineEnding = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
$normText   = $text   -replace "`r`n", "`n"
$normOld    = $oldBlock -replace "`r`n", "`n"
$normNew    = $newBlock -replace "`r`n", "`n"

if (-not $normText.Contains($normOld)) {
    Write-Host "ERROR: target block not found in $path" -ForegroundColor Red
    Write-Host "The file may already have been modified; inspect its current content." -ForegroundColor Yellow
    exit 1
}

# Safety net: keep a backup next to the original.
Copy-Item $path "$path.bak" -Force

$patched = $normText.Replace($normOld, $normNew) -replace "`n", $lineEnding
[System.IO.File]::WriteAllText((Resolve-Path $path), $patched, [System.Text.UTF8Encoding]::new($false))

Write-Host "Patched $path successfully." -ForegroundColor Green
Write-Host "Backup saved as $path.bak" -ForegroundColor DarkGray