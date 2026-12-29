package com.miku.ray.ui.preference.preferencesearch;

import java.util.Objects;

class HistoryItem extends ListItem {
    static final int TYPE = 1;
    private String term;

    HistoryItem(String term) {
        super();
        this.term = term;
    }

    @Override
    public int getType() {
        return TYPE;
    }

    String getTerm() {
        return term;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj instanceof HistoryItem) {
            return Objects.equals(((HistoryItem) obj).term, term);
        }
        return false;
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(term);
    }
}
