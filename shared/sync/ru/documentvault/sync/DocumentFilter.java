package ru.documentvault.sync;

import java.time.LocalDate;
import java.time.DateTimeException;

public enum DocumentFilter {
    ALL("Все файлы"), FAVORITES("Избранное"), EXPIRED("Просрочены"), SOON("До 30 дней"),
    NO_DATE("Без срока"), NO_TEXT("Без текста");

    private final String label;
    DocumentFilter(String label) { this.label = label; }
    @Override public String toString() { return label; }

    public boolean matches(String expiry, String text, LocalDate today) {
        return matches(expiry, text, today, false);
    }

    public boolean matches(String expiry, String text, LocalDate today, boolean favorite) {
        if (this == FAVORITES) return favorite;
        if (this == ALL) return true;
        if (this == NO_TEXT) return text == null || text.trim().isEmpty();
        if (expiry == null || expiry.isEmpty()) return this == NO_DATE;
        LocalDate date;
        try { date = LocalDate.parse(expiry); }
        catch (DateTimeException invalidLegacyDate) { return this == NO_DATE; }
        if (this == EXPIRED) return date.isBefore(today);
        return this == SOON && !date.isBefore(today) && !date.isAfter(today.plusDays(30));
    }
}
