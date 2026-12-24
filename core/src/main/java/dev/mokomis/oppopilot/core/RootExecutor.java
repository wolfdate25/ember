// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** One process per operation. Both pipes are drained independently within an overall deadline. */
public final class RootExecutor {
  @FunctionalInterface
  public interface ProcessLauncher {
    Process start() throws IOException;
  }

  private final ProcessLauncher launcher;

  public RootExecutor() {
    this(() -> new ProcessBuilder("su", "-c", "sh").redirectErrorStream(true).start());
  }

  public RootExecutor(ProcessLauncher launcher) {
    this.launcher = launcher;
  }

  private static final int OUTPUT_LIMIT = 12 * 1024 * 1024;
  private static final ExecutorService PIPES =
      Executors.newCachedThreadPool(
          r -> {
            Thread t = new Thread(r, "ember-root-pipe");
            t.setDaemon(true);
            return t;
          });

  public synchronized String run(String script) throws Exception {
    return run(script, 90, OUTPUT_LIMIT);
  }

  public synchronized String run(String script, int seconds) throws Exception {
    return run(script, seconds, OUTPUT_LIMIT);
  }

  /**
   * As {@link #run(String, int)} but with an explicit output cap. Used for the one-off read of the
   * ~21 MB Wi-Fi driver during analysis; keep the default elsewhere so a runaway command is bounded.
   */
  public synchronized String run(String script, int seconds, int maxBytes) throws Exception {
    final int limit = maxBytes;
    Process process;
    try {
      process = launcher.start();
    } catch (IOException e) {
      throw new IOException("Enable Ember in KernelSU → Superuser, then reload.", e);
    }
    Future<String> output =
        PIPES.submit(
            () -> {
              ByteArrayOutputStream bytes = new ByteArrayOutputStream();
              try (InputStream in = process.getInputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) != -1) {
                  if (bytes.size() + n > limit)
                    throw new IOException("Root response exceeded size limit");
                  bytes.write(chunk, 0, n);
                }
              }
              return bytes.toString("UTF-8").trim();
            });
    Future<?> input =
        PIPES.submit(
            () -> {
              try (OutputStream out = process.getOutputStream()) {
                out.write((script + "\n").getBytes(StandardCharsets.UTF_8));
              } catch (IOException e) {
                throw new UncheckedIOException(e);
              }
            });
    try {
      if (!process.waitFor(seconds, TimeUnit.SECONDS))
        throw new IOException(
            "Operation timed out. Reload and inspect recovery state before retrying.");
      String result = output.get(3, TimeUnit.SECONDS);
      if (process.exitValue() != 0)
        throw new IOException(result.isEmpty() ? "Root operation failed or access denied" : result);
      try {
        input.get(1, TimeUnit.SECONDS);
      } catch (ExecutionException e) {
        throw new IOException("Root input ended early; reload before retrying", e);
      }
      return result;
    } finally {
      process.destroyForcibly();
      output.cancel(true);
      input.cancel(true);
      try {
        process.getInputStream().close();
      } catch (IOException ignored) {
      }
      try {
        process.getOutputStream().close();
      } catch (IOException ignored) {
      }
    }
  }
}
