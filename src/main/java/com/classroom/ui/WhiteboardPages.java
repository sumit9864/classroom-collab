package com.classroom.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Session-local teacher pages. The active page lives in the shared editor.
 * Inactive pages hold data and history only, never JavaFX nodes or canvases.
 * Like the editor, use this on the JavaFX application thread.
 */
final class WhiteboardPages {
    private static final class Page {
        final UUID id = UUID.randomUUID();
        WhiteboardPane.SurfaceState saved;
    }

    private final WhiteboardPane editor;
    private final List<Page> pages = new ArrayList<>();
    private Page active = new Page();
    private Runnable onChange = () -> {};

    void setOnChange(Runnable callback) { onChange = callback; }

    boolean move(int offset) {
        int next = pages.indexOf(active) + offset;
        return next >= 0 && next < count() && select(pages.get(next).id);
    }

    WhiteboardPages(WhiteboardPane editor) {
        this.editor = editor;
        pages.add(active);
    }

    UUID activeId() { return active.id; }
    int activeNumber() { return pages.indexOf(active) + 1; }
    int count() { return pages.size(); }
    List<UUID> ids() { return pages.stream().map(p -> p.id).toList(); }

    // A late join needs the live text preview without committing the edit.
    WhiteboardPane.FullState currentContents() { return editor.getFullState(); }

    /** Insert directly after this page and inherit its current preset. */
    UUID addAfterActive() {
        active.saved = editor.saveSurface();
        int insertion = activeNumber();
        active = new Page();
        pages.add(insertion, active);
        editor.resetSurface();
        onChange.run();
        return active.id;
    }

    /** A stale ID or a second selection must leave the current gesture alone. */
    boolean select(UUID id) {
        Page next = find(id);
        if (next == null || next == active) return false;
        active.saved = editor.saveSurface();
        restore(next);
        onChange.run();
        return true;
    }

    /** Prefer the successor, then the predecessor. Always keep one usable page. */
    boolean delete(UUID id) {
        Page target = find(id);
        if (target == null) return false;
        if (target != active) {
            pages.remove(target);
            onChange.run();
            return true;
        }

        editor.finishPendingEdits();
        int index = pages.indexOf(target);
        pages.remove(index);
        if (pages.isEmpty()) {
            active = new Page();
            pages.add(active);
            editor.resetSurface();
        } else {
            restore(pages.get(Math.min(index, pages.size() - 1)));
        }
        onChange.run();
        return true;
    }

    private Page find(UUID id) {
        for (Page page : pages) if (page.id.equals(id)) return page;
        return null;
    }

    private void restore(Page page) {
        active = page;
        editor.restoreSurface(page.saved);
        page.saved = null;
    }
}
