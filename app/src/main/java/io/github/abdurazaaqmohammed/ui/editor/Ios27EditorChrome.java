package io.github.abdurazaaqmohammed.ui.editor;

import android.content.Context;
import android.content.res.Configuration;

import io.github.abdurazaaqmohammed.ui.common.theme.ThemePackEditorColors;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;

/**
 * iOS 27 look for the code area: flat gutter (no divider), iOS-blue caret and
 * handles, glass-like completion popup and a little extra line spacing.
 * Runs BEFORE theme-pack tokens so a pack always wins. Never touches text,
 * selection or scroll state.
 */
public final class Ios27EditorChrome {
    private static final int BLUE_LIGHT = 0xFF007AFF;
    private static final int BLUE_DARK = 0xFF0A84FF;

    private Ios27EditorChrome() { }

    public static void apply(Context context, CodeEditor editor) {
        if (context == null || editor == null) return;
        try {
            editor.setLineSpacingExtra(2.5f);
            EditorColorScheme s = editor.getColorScheme();
            if (s == null) return;
            // A pack that supplies the editor surface keeps full control.
            if (ThemePackEditorColors.hasEditorToken(context,
                    ThemePackEditorColors.TOKEN_EDITOR_BACKGROUND)) return;
            boolean dark = (context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            int blue = dark ? BLUE_DARK : BLUE_LIGHT;
            int bg = s.getColor(EditorColorScheme.WHOLE_BACKGROUND);
            s.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, bg);
            s.setColor(EditorColorScheme.LINE_DIVIDER, 0x00000000);
            s.setColor(EditorColorScheme.SELECTION_INSERT, blue);
            s.setColor(EditorColorScheme.SELECTION_HANDLE, blue);
            s.setColor(EditorColorScheme.LINE_NUMBER_CURRENT, blue);
            s.setColor(EditorColorScheme.COMPLETION_WND_BACKGROUND,
                    dark ? 0xF2262629 : 0xF7FFFFFF);
            s.setColor(EditorColorScheme.COMPLETION_WND_CORNER,
                    dark ? 0x33FFFFFF : 0x1F000000);
            s.setColor(EditorColorScheme.COMPLETION_WND_ITEM_CURRENT,
                    dark ? 0x330A84FF : 0x26007AFF);
        } catch (Throwable ignored) {
        }
    }
}
