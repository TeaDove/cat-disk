package app.catdisk

internal val schema = listOf(
    """
    CREATE TABLE IF NOT EXISTS sources(
        id TEXT PRIMARY KEY, locator TEXT UNIQUE NOT NULL, display_name TEXT NOT NULL
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS entries(
        source_id TEXT NOT NULL REFERENCES sources(id), id TEXT NOT NULL, parent_id TEXT,
        relative_path TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN ('folder','file')),
        bytes INTEGER, modified_ms INTEGER, captured_ms INTEGER, present INTEGER NOT NULL DEFAULT 1,
        PRIMARY KEY(source_id,id)
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS series(
        source_id TEXT NOT NULL REFERENCES sources(id), id TEXT NOT NULL, title TEXT NOT NULL,
        PRIMARY KEY(source_id,id)
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS review(
        source_id TEXT NOT NULL, entry_id TEXT NOT NULL, manual_status TEXT, category_id TEXT,
        tags_json TEXT NOT NULL DEFAULT '[]', series_id TEXT,
        PRIMARY KEY(source_id,entry_id),
        FOREIGN KEY(source_id,entry_id) REFERENCES entries(source_id,id),
        FOREIGN KEY(source_id,series_id) REFERENCES series(source_id,id),
        CHECK(manual_status IN ('protected','cleanup_candidate','organized'))
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS analysis(
        source_id TEXT NOT NULL, entry_id TEXT NOT NULL, model_revision TEXT NOT NULL,
        state TEXT NOT NULL, fingerprint TEXT, embedding BLOB, proposal_json TEXT,
        PRIMARY KEY(source_id,entry_id,model_revision),
        FOREIGN KEY(source_id,entry_id) REFERENCES entries(source_id,id)
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS scan_state(
        source_id TEXT PRIMARY KEY REFERENCES sources(id), complete INTEGER NOT NULL, gaps_json TEXT NOT NULL
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS series_standalone(
        source_id TEXT NOT NULL, entry_id TEXT NOT NULL,
        PRIMARY KEY(source_id,entry_id),
        FOREIGN KEY(source_id,entry_id) REFERENCES entries(source_id,id)
    )
    """,
    """
    CREATE TABLE IF NOT EXISTS identity_review_archive(
        archive_id INTEGER PRIMARY KEY, source_id TEXT NOT NULL REFERENCES sources(id),
        original_entry_id TEXT NOT NULL, stable_entry_id TEXT NOT NULL,
        manual_status TEXT, category_id TEXT, tags_json TEXT NOT NULL,
        series_id TEXT, series_title TEXT, standalone INTEGER NOT NULL
    )
    """,
    "CREATE INDEX IF NOT EXISTS review_members ON review(source_id,series_id)",
)
