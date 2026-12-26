// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.stylus;

import dev.mokomis.oppopilot.core.PropStore;
import dev.mokomis.oppopilot.core.RootExecutor;
import dev.mokomis.oppopilot.core.Shell;
import dev.mokomis.oppopilot.core.VectorCli;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Manages OPD2515 stylus low-latency configuration:
 *
 * <ul>
 *   <li>Touch scene XML ({@code /data/oplus/os/effecttouch/sys_touch_scene_config.xml}) backed up
 *       under {@code /data/adb/oppopilot/stylus} before first edit, updated atomically with
 *       original owner/mode/SELinux context preserved, followed by restarting {@code
 *       com.oplus.gesture} so {@code EffectTouchService} reloads immediately without a soft reboot.
 *   <li>Per-app hook flags ({@code persist.ember.stylus.p.<hash>}) read live by {@code
 *       StylusModuleEntry} in {@code system_server} to apply {@code OPlusVSyncModulator} offset
 *       ({@code -2.0 / +2.0}) and optional UAH event 157 boost.
 *   <li>Optional UAH event 157 boost ({@code persist.ember.stylus.uah}), applied only while a
 *       stylus-whitelisted app is in the foreground.
 * </ul>
 */
public final class StylusRepository {
  public static final String STOCK = "/odm/firmware/tp/ivy/vnd_touch_scene_config_main.xml";
  public static final String DEST = "/data/oplus/os/effecttouch/sys_touch_scene_config.xml";
  public static final String STATE = "/data/adb/oppopilot/stylus";

  public static final class GlobalState {
    public final boolean uahBoost;
    public final int whitelistedCount;
    public final boolean hasBackup;
    public final boolean touchXmlPresent;
    /** Whether Ember's stylus hooks logged ready in system_server since the last soft reboot. */
    public final boolean hooksReady;
    /** Whether Vector's log could be queried (false when Zygisk Next / Vector is absent). */
    public final boolean hooksKnown;

    public GlobalState(
        boolean uahBoost,
        int whitelistedCount,
        boolean hasBackup,
        boolean touchXmlPresent) {
      this(uahBoost, whitelistedCount, hasBackup, touchXmlPresent, false, false);
    }

    public GlobalState(
        boolean uahBoost,
        int whitelistedCount,
        boolean hasBackup,
        boolean touchXmlPresent,
        boolean hooksReady,
        boolean hooksKnown) {
      this.uahBoost = uahBoost;
      this.whitelistedCount = whitelistedCount;
      this.hasBackup = hasBackup;
      this.touchXmlPresent = touchXmlPresent;
      this.hooksReady = hooksReady;
      this.hooksKnown = hooksKnown;
    }
  }

  private final RootExecutor root;
  private String currentXml;
  private String currentHash;
  private Set<String> cachedManaged = Collections.emptySet();
  private final Map<String, Boolean> propFlags = new HashMap<>();
  private boolean loaded;

  public StylusRepository(RootExecutor root) {
    this.root = root;
  }

  static String hash(String value) throws Exception {
    StringBuilder s = new StringBuilder();
    for (byte b :
        MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))
      s.append(String.format("%02x", b & 255));
    return s.toString();
  }

  private static String guards() {
    return Shell.guard()
        + "S=" + STOCK + "\n"
        + "D=" + DEST + "\n"
        + "R=" + STATE + "\n"
        + "[ ! -L \"$D\" ] && [ ! -L \"$R\" ] || fail 'Unsafe stylus config symlink'\n";
  }

  /** Loads current touch XML and {@code persist.ember.stylus.p.*} properties. */
  public void load() throws Exception {
    String out =
        root.run(
            guards()
                + "if [ -f \"$D\" ]; then base64 \"$D\" | tr -d '\\n'; "
                + "elif [ -f \"$S\" ]; then base64 \"$S\" | tr -d '\\n'; "
                + "else printf ABSENT; fi\n"
                + "echo\n"
                + PropStore.readPrefixScript("persist.ember.stylus.p."));
    String[] lines = out.split("\\n");
    if (lines.length < 1 || lines[0].equals("ABSENT") || lines[0].trim().isEmpty()) {
      throw new IOException("Touch scene config not found on device");
    }
    currentXml = new String(Base64.getMimeDecoder().decode(lines[0].trim()), StandardCharsets.UTF_8);
    currentHash = hash(currentXml);
    cachedManaged = new LinkedHashSet<>(new TouchScenePolicy(currentXml).managedPackages());

    propFlags.clear();
    StringBuilder propsBlock = new StringBuilder();
    for (int i = 1; i < lines.length; i++) propsBlock.append(lines[i]).append('\n');
    for (Map.Entry<String, String> e : PropStore.parseGetprop(propsBlock.toString()).entrySet()) {
      propFlags.put(e.getKey(), "1".equals(e.getValue()));
    }
    loaded = true;
  }

  /**
   * Per-app status: {@code 2} = enabled in both touch XML and VRR hook prop, {@code 1} = partial,
   * {@code 0} = off, {@code -1} = unavailable (not loaded or stock Notes).
   */
  public int status(String pkg) {
    if (!loaded || currentXml == null || TouchScenePolicy.STOCK_NOTE_PACKAGE.equals(pkg)) return -1;
    boolean inXml = cachedManaged.contains(pkg);
    boolean inProp =
        Boolean.TRUE.equals(propFlags.get(StylusSettings.packagePropertyFor(pkg)));
    if (inXml && inProp) return 2;
    if (inXml || inProp) return 1;
    return 0;
  }

  public Set<String> managedPackages() throws IOException {
    if (!loaded || currentXml == null) return Collections.emptySet();
    return Collections.unmodifiableSet(cachedManaged);
  }

  /**
   * Adds or removes {@code pkg} in both the HBP touch scene XML and the {@code system_server} VRR
   * hook property. Refuses to write if another app in {@code allPackages} shares the same property
   * hash key or if another tool modified the touch XML outside Ember.
   */
  public void setPackage(String pkg, boolean enabled, Collection<String> allPackages)
      throws Exception {
    Shell.packageName(pkg);
    if (!loaded || currentXml == null) load();
    String key = StylusSettings.packagePropertyFor(pkg);
    if (allPackages != null) {
      for (String other : allPackages) {
        if (!other.equals(pkg) && StylusSettings.packagePropertyFor(other).equals(key)) {
          throw new IllegalStateException(
              "Stylus property hash collision with " + other + ". No rule was changed.");
        }
      }
    }
    String nextXml = new TouchScenePolicy(currentXml).change(pkg, enabled);
    String nextHash = hash(nextXml);
    String encoded = Base64.getEncoder().encodeToString(nextXml.getBytes(StandardCharsets.UTF_8));
    String propVal = enabled ? "1" : "0";

    String script =
        guards()
            + Shell.lock("stylus")
            + "if [ ! -f \"$D\" ]; then\n"
            + "  [ -f \"$S\" ] || fail 'Stock touch scene config missing'\n"
            + "  mkdir -p \"$(dirname \"$D\")\"\n"
            + "  cp -a \"$S\" \"$D\"\n"
            + "fi\n"
            + "actual=$(sha256sum \"$D\" | cut -d' ' -f1)\n"
            + "[ \"$actual\" = '" + currentHash + "' ] || fail 'Touch scene config changed; reload first'\n"
            + "if [ -d \"$R\" ]; then\n"
            + "  [ -f \"$R/ready\" ] || fail 'Incomplete stylus backup state; restore before retrying'\n"
            + "  [ \"$(cat \"$R/expected\")\" = \"$actual\" ] || fail 'Touch scene config was updated outside Ember (e.g. ColorOS RUS); use Restore or reload'\n"
            + "else\n"
            + "  mkdir -p \"$R\"\n"
            + "  chmod 700 \"$R\"\n"
            + "  cp -a \"$D\" \"$R/original.xml\"\n"
            + "  printf '%s' \"$actual\" > \"$R/stock-hash\"\n"
            + "  printf '%s' \"$actual\" > \"$R/expected\"\n"
            + "  touch \"$R/ready\"\n"
            + "fi\n"
            + "OWNER=$(stat -c '%u:%g' \"$D\" 2>/dev/null || echo '0:0')\n"
            + "MODE=$(stat -c '%a' \"$D\" 2>/dev/null || echo '600')\n"
            + "TMP=\"$D.ember-tmp\"\n"
            + "base64 -d > \"$TMP\" <<'OPPOPILOT_STYLUS_XML'\n"
            + encoded
            + "\nOPPOPILOT_STYLUS_XML\n"
            + "[ \"$(sha256sum \"$TMP\" | cut -d' ' -f1)\" = '" + nextHash + "' ] || { rm -f \"$TMP\"; fail 'Written touch XML hash mismatch'; }\n"
            + "chown \"$OWNER\" \"$TMP\"\n"
            + "chmod \"$MODE\" \"$TMP\"\n"
            + "chcon --reference=\"$D\" \"$TMP\" 2>/dev/null || true\n"
            + "mv \"$TMP\" \"$D\"\n"
            + "printf '%s' '" + nextHash + "' > \"$R/expected\"\n"
            + PropStore.setScript(key, propVal, "Stylus property write failed")
            + "am force-stop com.oplus.gesture >/dev/null 2>&1 || true\n"
            + "sleep 1\n"
            + "am start-service -n com.oplus.gesture/.effecttouch.EffectTouchService >/dev/null 2>&1 || true\n"
            + "am start-service -n com.oplus.gesture/.edgetouch.EdgeTouchService >/dev/null 2>&1 || true\n"
            + "echo ok\n";

    root.run(script);
    currentXml = nextXml;
    currentHash = nextHash;
    cachedManaged = new LinkedHashSet<>(new TouchScenePolicy(nextXml).managedPackages());
    propFlags.put(key, enabled);
  }

  /** Restores the backed-up original (or vendor stock) touch XML and clears per-app VRR props. */
  public void restoreStock() throws Exception {
    String script =
        guards()
            + Shell.lock("stylus")
            + "SRC=\"$S\"\n"
            + "if [ -f \"$R/original.xml\" ]; then SRC=\"$R/original.xml\"; fi\n"
            + "[ -f \"$SRC\" ] || fail 'No backup or stock touch config found'\n"
            + "OWNER=$(stat -c '%u:%g' \"$D\" 2>/dev/null || echo '0:0')\n"
            + "MODE=$(stat -c '%a' \"$D\" 2>/dev/null || echo '600')\n"
            + "TMP=\"$D.ember-tmp\"\n"
            + "cp -a \"$SRC\" \"$TMP\"\n"
            + "chown \"$OWNER\" \"$TMP\"\n"
            + "chmod \"$MODE\" \"$TMP\"\n"
            + "chcon --reference=\"$D\" \"$TMP\" 2>/dev/null || true\n"
            + "mv \"$TMP\" \"$D\"\n"
            + "rm -rf \"$R\"\n"
            + "for k in $(getprop | grep '^\\[persist\\.ember\\.stylus\\.p\\.' | sed 's/^\\[\\([^]]*\\)\\].*/\\1/'); do\n"
            + "  setprop \"$k\" 0 || true\n"
            + "done\n"
            + "am force-stop com.oplus.gesture >/dev/null 2>&1 || true\n"
            + "sleep 1\n"
            + "am start-service -n com.oplus.gesture/.effecttouch.EffectTouchService >/dev/null 2>&1 || true\n"
            + "am start-service -n com.oplus.gesture/.edgetouch.EdgeTouchService >/dev/null 2>&1 || true\n"
            + "echo ok\n";
    root.run(script);
    loaded = false;
    cachedManaged = Collections.emptySet();
    propFlags.clear();
    load();
  }

  /** Reads Stylus state (UAH boost toggle, whitelist count, backup presence, hook readiness). */
  public GlobalState readGlobalState() throws Exception {
    VectorCli.Snapshot snap = VectorCli.cached(root);
    StringBuilder script =
        new StringBuilder(guards())
            .append("echo \"uah=$(getprop ").append(StylusSettings.UAH_BOOST).append(")\"\n")
            .append("if [ -f \"$R/original.xml\" ]; then echo 'backup=1'; else echo 'backup=0'; fi\n")
            .append("if [ -f \"$D\" ]; then echo 'xml=1'; base64 \"$D\" | tr -d '\\n'; echo; ")
            .append("else echo 'xml=0'; echo 'ABSENT'; fi\n");
    if (snap == null) {
      script
          .append(VectorCli.SHELL_HELPER)
          .append("if [ -f \"$APK\" ]; then echo \"hook=$(vcli log cat | grep -c 'Ember stylus hooks ready in system' || true)\"; fi\n");
    }
    String out = root.run(script.toString());
    boolean uah = false;
    boolean backup = false;
    boolean xmlPresent = false;
    int count = 0;
    boolean hooksReady = snap != null && snap.hasLog("Ember stylus hooks ready in system");
    boolean hooksKnown = snap != null && snap.daemonPresent;
    String[] lines = out.split("\\n");
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i].trim();
      if (line.startsWith("uah=")) {
        uah = StylusSettings.isUahBoostEnabled(line.substring(4));
      } else if (line.startsWith("backup=")) {
        backup = "1".equals(line.substring(7));
      } else if (line.startsWith("hook=")) {
        try {
          hooksReady = Integer.parseInt(line.substring(5).trim()) > 0;
          hooksKnown = true;
        } catch (NumberFormatException ignored) {
        }
      } else if (line.startsWith("xml=")) {
        xmlPresent = "1".equals(line.substring(4));
        if (xmlPresent && i + 1 < lines.length && !"ABSENT".equals(lines[i + 1].trim())) {
          try {
            String xml =
                new String(
                    Base64.getMimeDecoder().decode(lines[i + 1].trim()), StandardCharsets.UTF_8);
            count = new TouchScenePolicy(xml).managedPackages().size();
          } catch (Exception ignored) {
          }
        }
      }
    }
    return new GlobalState(uah, count, backup, xmlPresent, hooksReady, hooksKnown);
  }

  public String setUahBoost(boolean enabled) throws Exception {
    String val = enabled ? "1" : "0";
    root.run(
        Shell.guard()
            + Shell.lock("stylus")
            + PropStore.setScript(StylusSettings.UAH_BOOST, val, "Property write failed")
            + "echo ok\n");
    return "Saved.";
  }
}
