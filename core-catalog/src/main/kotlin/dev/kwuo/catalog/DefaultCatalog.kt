package dev.kwuo.catalog

object DefaultCatalog {
    val actions: List<CatalogAction> = listOf(
        CatalogAction("list", "Show my files", "ls -la", listOf("show", "list", "files", "folder"), "safe"),
        CatalogAction("where", "Where am I?", "pwd", listOf("where", "location", "folder"), "safe"),
        CatalogAction("open", "Open a folder", "cd {dir}", listOf("open", "go", "folder"), "safe"),
        CatalogAction("read", "Read a file", "cat {file}", listOf("read", "view", "show"), "safe"),
        CatalogAction("edit", "Edit a file", "nano {file}", listOf("edit", "write", "change"), "safe"),
        CatalogAction("newfile", "Make a new file", "touch {name}", listOf("new", "create", "file"), "safe"),
        CatalogAction("newdir", "Make a new folder", "mkdir {name}", listOf("new", "create", "folder"), "safe"),
        CatalogAction("copy", "Copy something", "cp -ri -- {path} {dest}", listOf("copy", "duplicate"), "caution"),
        CatalogAction("move", "Move or rename", "mv -i -- {path} {dest}", listOf("move", "rename"), "caution"),
        CatalogAction("bin", "Move to Bin", "mkdir -p ~/.kwuo/bin && mv --backup=numbered -- {path} ~/.kwuo/bin/", listOf("delete", "remove", "trash", "clean"), "caution"),
        CatalogAction("big", "What is using space?", "du -ah . | sort -rh | head -n 15", listOf("space", "big", "large", "storage", "full"), "safe"),
        CatalogAction("find", "Find a file by name", "find . -iname {pattern}", listOf("find", "search", "where"), "safe"),
        CatalogAction("text", "Search inside files", "grep -rn -- {text} .", listOf("search", "word", "text", "inside"), "safe"),
        CatalogAction("python", "Install Python", "pkg install python", listOf("install", "python"), "caution"),
        CatalogAction("run", "Run a Python file", "python {file}", listOf("run", "start", "python"), "caution", listOf("python")),
        CatalogAction("serve", "Share this folder as a website", "python -m http.server 8000 --bind 127.0.0.1", listOf("server", "website", "serve"), "caution", listOf("python")),
        CatalogAction("download", "Download from a link", "curl -LO -- {url}", listOf("download", "link", "get"), "caution"),
        CatalogAction("update", "Update my tools", "pkg upgrade", listOf("update", "upgrade"), "caution"),
    )
}
