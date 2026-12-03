package cn.crossdesk.mobile;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.IntConsumer;

/**
 * Bottom navigation. Three destinations, one accent, one hairline; the selected
 * cell is the only coloured thing on the bar.
 */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic bar with a fixed destination list.
final class TabBar extends LinearLayout {
    private final MobileUi ui;
    private final android.widget.ImageView[] glyphs;
    private final TextView[] labels;
    private final IntConsumer changed;
    private int selected = -1, bottomInset;

    TabBar(MobileUi ui, String[] titles, String[] glyphNames, int selection, IntConsumer changed) {
        super(ui.context);
        this.ui = ui;
        this.changed = changed;
        setOrientation(VERTICAL);
        setBackgroundColor(MobileUi.CARD);
        addView(ui.hairline(), new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(.6f))));

        LinearLayout row = new LinearLayout(ui.context);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, new LinearLayout.LayoutParams(-1, ui.dp(MobileUi.TAB) - Math.max(1, ui.dp(.6f))));

        glyphs = new android.widget.ImageView[titles.length];
        labels = new TextView[titles.length];
        for (int i = 0; i < titles.length; i++) {
            final int index = i;
            LinearLayout cell = new LinearLayout(ui.context);
            cell.setOrientation(VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setBackgroundColor(0x00000000);
            cell.setClickable(true);
            cell.setFocusable(true);
            cell.setContentDescription(titles[i]);
            cell.setOnClickListener(view -> select(index));

            android.widget.ImageView glyph = ui.glyph(glyphNames[i], MobileUi.TERTIARY);
            glyphs[i] = glyph;
            cell.addView(glyph, ui.size(22, 22));
            ui.gap(cell, 3);

            TextView label = ui.text(titles[i], 11, false);
            label.setGravity(Gravity.CENTER);
            label.setTextColor(MobileUi.TERTIARY);
            labels[i] = label;
            cell.addView(label, new LinearLayout.LayoutParams(-2, -2));

            row.addView(cell, new LinearLayout.LayoutParams(0, -1, 1));
        }
        setSelected(Math.max(0, selection));
    }

    /** The bar paints behind the system navigation area instead of above it. */
    void setBottomInset(int inset) {
        if (inset == bottomInset) return;
        bottomInset = inset;
        setPadding(0, 0, 0, inset);
        android.view.ViewGroup.LayoutParams params = getLayoutParams();
        if (params != null) { params.height = ui.dp(MobileUi.TAB) + inset; setLayoutParams(params); }
    }

    void setSelected(int index) {
        if (index < 0 || index >= glyphs.length) return;
        selected = index;
        for (int i = 0; i < glyphs.length; i++) {
            boolean active = i == index;
            int tint = active ? MobileUi.BLUE : MobileUi.TERTIARY;
            glyphs[i].setColorFilter(tint);
            labels[i].setTextColor(tint);
            labels[i].setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            labels[i].setAlpha(active ? 1f : .92f);
            View cell = (View) glyphs[i].getParent();
            cell.setSelected(active);
            cell.setContentDescription(labels[i].getText());
        }
    }

    private void select(int index) {
        if (index == selected) return;
        setSelected(index);
        changed.accept(index);
    }
}
