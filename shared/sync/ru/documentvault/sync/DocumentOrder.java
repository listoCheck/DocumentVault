package ru.documentvault.sync;

import java.text.Collator;
import java.util.Comparator;
import java.util.Locale;
import java.util.function.Function;

public enum DocumentOrder {
    NEWEST("Сначала новые"), NAME("По названию"), EXPIRY("По сроку");
    private final String label;
    DocumentOrder(String label) { this.label = label; }
    @Override public String toString() { return label; }

    /** Stable order for ties. Confirmed dates use the ISO yyyy-MM-dd format. */
    public <T> Comparator<T> comparator(Function<T,String> name, Function<T,String> date) {
        if (this == NEWEST) return (a,b) -> 0;
        Collator ru = Collator.getInstance(new Locale("ru"));
        ru.setStrength(Collator.SECONDARY);
        Comparator<T> alphabetical = (a,b) -> ru.compare(name.apply(a), name.apply(b));
        if (this == NAME) return alphabetical;
        return Comparator.comparing(date, Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(alphabetical);
    }
}
