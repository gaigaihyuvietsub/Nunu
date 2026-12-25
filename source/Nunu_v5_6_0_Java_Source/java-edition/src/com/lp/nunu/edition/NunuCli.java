package com.lp.nunu.edition;

import com.lp.nunu.runtime.NunuSubsetRunner;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Nunu Java Edition v5.6.0 CLI:
 *   nunu-java run <file.nni>
 *   nunu-java eval "<nunu code>"
 *   nunu-java repl
 *   nunu-java pack-apk <entry.nni> <output.apk> [--name NAME] [--package PKG] [--version VER] [--code N] [--self-host]
 *   nunu-java version
 */
public final class NunuCli {
    public static final String VERSION = "Nunu Java Edition 5.6.0";

    private static NunuSubsetRunner createRunner(File baseDir) {
        return new NunuSubsetRunner(
            path -> {
                File f = new File(path);
                if (!f.isAbsolute() && !f.exists()) {
                    f = new File(baseDir, path);
                }
                if (!f.exists()) {
                    throw new IOException("Cannot import: " + path);
                }
                return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            },
            System.out::println,
            null
        );
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            printUsage();
            return;
        }
        String cmd = args[0];
        switch (cmd) {
            case "version":
            case "--version":
            case "-v":
                System.out.println(VERSION);
                break;

            case "run": {
                if (args.length < 2) {
                    System.err.println("Usage: nunu-java run <file.nni>");
                    System.exit(2);
                }
                File file = new File(args[1]).getAbsoluteFile();
                String code = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                NunuSubsetRunner runner = createRunner(file.getParentFile());
                runner.execute(code);
                break;
            }

            case "eval": {
                if (args.length < 2) {
                    System.err.println("Usage: nunu-java eval \"<code>\"");
                    System.exit(2);
                }
                NunuSubsetRunner runner = createRunner(new File(".").getAbsoluteFile());
                runner.execute(args[1]);
                break;
            }

            case "repl": {
                System.out.println(VERSION + " REPL (type 'exit' to quit)");
                NunuSubsetRunner runner = createRunner(new File(".").getAbsoluteFile());
                BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                while (true) {
                    System.out.print("nunu> ");
                    System.out.flush();
                    String line = br.readLine();
                    if (line == null || line.trim().equals("exit") || line.trim().equals("quit")) break;
                    if (line.trim().isEmpty()) continue;
                    try {
                        runner.execute(line);
                    } catch (Throwable t) {
                        System.err.println("[ERROR] " + t.getMessage());
                    }
                }
                break;
            }

            case "pack-apk": {
                if (args.length < 3) {
                    System.err.println("Usage: nunu-java pack-apk <entry.nni> <output.apk> [--name NAME] [--package PKG] [--version VER] [--code N] [--self-host]");
                    System.exit(2);
                }
                ApkPackager.Config cfg = new ApkPackager.Config();
                cfg.entryNni = new File(args[1]).getAbsoluteFile();
                cfg.outputApk = new File(args[2]).getAbsoluteFile();
                cfg.nunuRoot = detectNunuRoot();
                for (int i = 3; i < args.length; i++) {
                    switch (args[i]) {
                        case "--name":
                            cfg.appName = args[++i];
                            break;
                        case "--package":
                            cfg.packageName = args[++i];
                            break;
                        case "--version":
                            cfg.versionName = args[++i];
                            break;
                        case "--code":
                            cfg.versionCode = Integer.parseInt(args[++i]);
                            break;
                        case "--root":
                            cfg.nunuRoot = new File(args[++i]).getAbsoluteFile();
                            break;
                        case "--assets":
                            cfg.extraAssetsDir = new File(args[++i]).getAbsoluteFile();
                            break;
                        case "--self-host":
                            cfg.isSelfHost = true;
                            break;
                        default:
                            throw new IllegalArgumentException("Unknown option: " + args[i]);
                    }
                }
                System.out.println("Packaging APK: " + cfg.outputApk.getName() + " (" + cfg.packageName + ")...");
                ApkPackager.packageApk(cfg);
                System.out.println("APK built & signed: " + cfg.outputApk.getAbsolutePath() + " (" + cfg.outputApk.length() + " bytes)");
                break;
            }

            default:
                System.err.println("Unknown command: " + cmd);
                printUsage();
                System.exit(2);
        }
    }

    private static File detectNunuRoot() {
        String env = System.getenv("NUNU_HOME");
        if (env != null && !env.isEmpty()) {
            File f = new File(env);
            if (f.isDirectory()) return f;
        }
        return new File(".").getAbsoluteFile();
    }

    private static void printUsage() {
        System.out.println(VERSION);
        System.out.println("Commands:");
        System.out.println("  run <file.nni>                 Run a Nunu script");
        System.out.println("  eval \"<code>\"                  Evaluate Nunu code");
        System.out.println("  repl                           Start interactive REPL");
        System.out.println("  pack-apk <in.nni> <out.apk>    Package a Nunu app into a real signed APK");
        System.out.println("  version                        Show version");
    }
}
