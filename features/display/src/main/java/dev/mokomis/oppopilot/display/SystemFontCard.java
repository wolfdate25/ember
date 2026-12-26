// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import android.content.Context;
import android.graphics.Typeface;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.mokomis.oppopilot.core.*;

/** Package-private UI card renderer and selection state for System Font controls. */
final class SystemFontCard {
  private SystemFontCard() {}

  static final class PendingFont {
    PickedFile picked;
    FontInspector.Info info;
    String scope = FontInspector.SCOPE_ALL;
    String error;
  }

  static void render(
      Context c,
      LinearLayout box,
      SystemFontRepository.Status st,
      PendingFont pending,
      SystemFontRepository repo,
      FeatureHost h,
      Runnable reload) {
    box.removeAllViews();
    Views.statusRow(
        box,
        "Current state",
        st.mounted() ? Boolean.TRUE : null,
        st.mounted() ? "Mounted (" + st.activeMountCount + " files)" : "Stock");
    if (st.hasSavedFont && !st.savedName.isEmpty()) {
      Views.statusRow(
          box,
          "Saved font",
          st.mounted() ? Boolean.TRUE : null,
          st.savedName + " · " + FontInspector.scopeLabel(st.savedScope));
      if (!st.savedSummary.isEmpty()) Views.caption(box, st.savedSummary);
      Views.statusRow(
          box,
          "Auto-apply on cold boot",
          st.bootEnabled ? Boolean.TRUE : Boolean.FALSE,
          st.bootEnabled ? "ON (permanent root)" : "OFF (stock on cold reboot)");
    }
    if (st.bootPending) {
      Views.callout(
          box,
          Views.Tone.WARNING,
          "Cold-boot verification marker present",
          "A previous cold-boot font mount has not cleared its completion marker yet. If a boot"
              + " fails, the next cold boot skips custom fonts automatically.");
    }
    if (st.lastStatus.startsWith("error:")) {
      Views.callout(box, Views.Tone.DANGER, "Last font operation failed", st.lastStatus);
    }

    if (pending.error != null) {
      Views.callout(box, Views.Tone.WARNING, "Font file not usable", pending.error);
    }

    if (pending.picked != null && pending.info != null) {
      Views.heading(box, "Selected: " + pending.picked.displayName);
      Views.caption(box, pending.info.summary());
      TextView preview = Views.output(box, "다람쥐 헌 쳇바퀴에 타고파\nThe quick brown fox jumps 0123456789");
      preview.setTextSize(Views.HEADING);
      try {
        Typeface tf = Typeface.createFromFile(pending.picked.file);
        preview.setTypeface(tf);
      } catch (Throwable ignored) {
      }

      Views.caption(box, "Apply scope:");
      LinearLayout scopeRow = Views.actions(box);
      for (String sc :
          new String[] {
            FontInspector.SCOPE_ALL, FontInspector.SCOPE_KOREAN, FontInspector.SCOPE_LATIN
          }) {
        boolean on = sc.equals(pending.scope);
        String label = FontInspector.scopeLabel(sc);
        Runnable pickScope =
            () -> {
              pending.scope = sc;
              render(c, box, st, pending, repo, h, reload);
            };
        if (on) Views.primaryButton(scopeRow, "✓ " + label, pickScope);
        else Views.button(scopeRow, label, pickScope);
      }
    }

    LinearLayout row = Views.actions(box);
    Views.button(
        row,
        pending.picked == null ? "Choose font (.ttf / .otf)" : "Choose another font",
        () ->
            h.pickFile(
                picked -> {
                  pending.picked = picked;
                  pending.info = null;
                  pending.error = null;
                  try {
                    FontInspector.Info info = FontInspector.inspect(picked.file);
                    pending.info = info;
                    if (info.hasKorean && info.hasLatin) pending.scope = FontInspector.SCOPE_ALL;
                    else if (info.hasKorean) pending.scope = FontInspector.SCOPE_KOREAN;
                    else if (info.hasLatin) pending.scope = FontInspector.SCOPE_LATIN;
                  } catch (Exception e) {
                    pending.error = e.getMessage() == null ? e.toString() : e.getMessage();
                  }
                  render(c, box, st, pending, repo, h, reload);
                }));

    if (pending.picked != null && pending.info != null) {
      Views.primaryButton(
          row,
          "Apply font",
          () -> {
            try {
              FontInspector.checkCompatibility(pending.info, pending.scope);
            } catch (IllegalArgumentException e) {
              h.message(e.getMessage());
              return;
            }
            h.confirm(
                "Apply system font?",
                "Mount "
                    + pending.picked.displayName
                    + " ("
                    + FontInspector.scopeLabel(pending.scope)
                    + ") over system fonts without modifying /system.\n\n"
                    + "A soft reboot is required to load the new font. Test it before enabling"
                    + " cold-boot auto-apply (permanent root). On temporary root, a cold reboot"
                    + " always restores stock fonts.",
                "Apply",
                () ->
                    h.task(
                        "Mounting system font",
                        () ->
                            repo.apply(
                                pending.picked.file,
                                pending.picked.displayName,
                                pending.info,
                                pending.scope),
                        msg -> {
                          h.message(msg);
                          h.softRebootPending("System font");
                          reload.run();
                        }));
          });
    } else if (st.hasSavedFont && !st.mounted()) {
      Views.primaryButton(
          row,
          "Re-apply saved font",
          () ->
              h.task(
                  "Re-mounting saved font",
                  repo::reapplySaved,
                  msg -> {
                    h.message(msg);
                    h.softRebootPending("System font");
                    reload.run();
                  }));
    }

    if (st.hasSavedFont) {
      LinearLayout bootRow = Views.actions(box);
      boolean enableBoot = !st.bootEnabled;
      Views.button(
          bootRow,
          enableBoot ? "Enable cold-boot auto-apply…" : "Disable cold-boot auto-apply…",
          () ->
              h.confirm(
                  enableBoot
                      ? "Auto-apply font on cold boot?"
                      : "Disable cold-boot font auto-apply?",
                  enableBoot
                      ? "Installs a post-fs-data.d helper for permanent KernelSU root so this"
                          + " verified font persists across cold reboots. Guarded by a boot-failure"
                          + " tripwire that auto-disables if a boot does not complete. Has no"
                          + " effect on temporary root."
                      : "Removes the post-fs-data.d helper. Future cold reboots will start with"
                          + " stock fonts until you re-apply.",
                  enableBoot ? "Enable" : "Disable",
                  () ->
                      h.task(
                          enableBoot
                              ? "Enabling cold-boot font auto-apply"
                              : "Disabling cold-boot font auto-apply",
                          () -> repo.setBootPersistence(enableBoot),
                          msg -> {
                            h.message(msg);
                            reload.run();
                          })));
    }

    if (st.mounted() || st.hasSavedFont) {
      LinearLayout restoreRow = Views.actions(box);
      Views.dangerButton(
          restoreRow,
          "Restore stock font",
          () ->
              h.confirm(
                  "Restore stock font?",
                  "Unmounts custom font bindings and clears the saved font copy. Soft reboot"
                      + " afterwards to return every app to stock fonts.",
                  "Restore",
                  () ->
                      h.task(
                          "Restoring stock font",
                          () -> repo.restore(true),
                          msg -> {
                            pending.picked = null;
                            pending.info = null;
                            pending.error = null;
                            h.message(msg);
                            h.softRebootPending("Stock font");
                            reload.run();
                          })));
    }
  }
}
