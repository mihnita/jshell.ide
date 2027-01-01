package com.github.mnita.jshellide.ui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.PaintEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;

/**
 * A line number column painted to the left of a {@link StyledText}.
 *
 * <p>The parent must use a {@link org.eclipse.swt.layout.GridLayout} with two columns,
 * the ruler is placed before the text widget. The text widget must not wrap lines.
 */
public class LineNumberRuler {

    private static final int PADDING_LEFT = 8;
    private static final int PADDING_RIGHT = 8;
    private static final int MIN_DIGITS = 2;

    private final StyledText text;
    private final Canvas canvas;
    private final GridData layoutData;

    // Owned colors, derived from the editor colors
    private Color background;
    private Color numberColor;
    private Color currentLineColor;

    private int digits = -1;

    public LineNumberRuler(Composite parent, StyledText text) {
        this.text = text;
        this.canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED);
        canvas.moveAbove(text);
        layoutData = new GridData(SWT.FILL, SWT.FILL, false, true);
        canvas.setLayoutData(layoutData);

        canvas.addPaintListener(this::paint);
        canvas.addDisposeListener(e -> disposeColors());
        // Any repaint of the text (scrolling, resizing, editing) repaints the numbers
        text.addListener(SWT.Paint, e -> canvas.redraw());
        text.addListener(SWT.Modify, e -> updateWidth());
        text.addCaretListener(e -> canvas.redraw());

        setColors(text.getBackground().getRGB(), text.getForeground().getRGB());
        updateWidth();
    }

    /**
     * Sets the colors from the editor background and foreground.
     * The ruler keeps its own copies, so the given colors can be disposed afterwards.
     */
    public void setColors(RGB editorBackground, RGB editorForeground) {
        disposeColors();
        background = new Color(canvas.getDisplay(), blend(editorBackground, editorForeground, 0.06));
        numberColor = new Color(canvas.getDisplay(), blend(editorForeground, editorBackground, 0.55));
        currentLineColor = new Color(canvas.getDisplay(), editorForeground);
        canvas.redraw();
    }

    /** Must be called after the font of the text widget changed. */
    public void fontChanged() {
        digits = -1;
        updateWidth();
        canvas.redraw();
    }

    /** Resizes the ruler when the number of digits needed for the line count changes. */
    private void updateWidth() {
        int needed = Math.max(MIN_DIGITS, Integer.toString(text.getLineCount()).length());
        if (needed == digits) {
            return;
        }
        digits = needed;
        GC gc = new GC(canvas);
        try {
            gc.setFont(text.getFont());
            layoutData.widthHint = PADDING_LEFT + gc.stringExtent("0".repeat(digits)).x + PADDING_RIGHT;
        } finally {
            gc.dispose();
        }
        canvas.getParent().layout(true);
    }

    private void paint(PaintEvent e) {
        GC gc = e.gc;
        Rectangle area = canvas.getClientArea();
        gc.setBackground(background);
        gc.fillRectangle(area);
        gc.setFont(text.getFont());

        int lineCount = text.getLineCount();
        int caretLine = text.getLineAtOffset(text.getCaretOffset());
        // Start one line above the top index, it can be partially visible
        for (int line = Math.max(0, text.getTopIndex() - 1); line < lineCount; line++) {
            int y = text.getLinePixel(line);
            if (y > area.height) {
                break;
            }
            String number = Integer.toString(line + 1);
            int x = area.width - PADDING_RIGHT - gc.stringExtent(number).x;
            gc.setForeground(line == caretLine ? currentLineColor : numberColor);
            gc.drawString(number, x, y, true);
        }
    }

    private void disposeColors() {
        for (Color color : new Color[] {background, numberColor, currentLineColor}) {
            if (color != null && !color.isDisposed()) {
                color.dispose();
            }
        }
    }

    /** Returns {@code from} moved towards {@code to} by {@code amount} (0..1). */
    private static RGB blend(RGB from, RGB to, double amount) {
        return new RGB(
                (int) Math.round(from.red + (to.red - from.red) * amount),
                (int) Math.round(from.green + (to.green - from.green) * amount),
                (int) Math.round(from.blue + (to.blue - from.blue) * amount));
    }
}
