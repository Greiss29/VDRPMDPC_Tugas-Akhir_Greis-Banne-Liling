/*
 * VDRPMDPC_GWO_BA.java - GWO vs BA, dataset Semi-Urban 20/40/60/100 (dan Urban 40/60/100).
 * Satu file Java + dua CSV untuk instans yang sedang diuji.
 *
 * UBAH CUKUP SATU BARIS DATASET DI BAWAH:
 *   "Semi-Urban_20" -> "Semi-Urban_40" / "Semi-Urban_60" / "Semi-Urban_100"
 *
 * CSV: Van_<DATASET>.csv dan Drone_<DATASET>.csv
 * Harus berada di folder yang sama dengan file Java (atau subfolder Data).
 *
 * Jalankan:
 *   java VDRPMDPC_GWO_BA.java                  -> pengujian penuh (3 populasi x 10 run x 2 algoritma = 60 run)
 *   java VDRPMDPC_GWO_BA.java --detail         -> 1 run demonstrasi, tampil tahap demi tahap sesuai flowchart
 *   java VDRPMDPC_GWO_BA.java --pilot          -> uji cepat (5 iterasi, 2 run)
 *   java VDRPMDPC_GWO_BA.java --battery 1680   -> baterai besar (default 1080)
 *
 * Eksperimen: populasi 20/30/50, iterasi 100, 10 seed (1..10).
 * Objective: waktu penyelesaian pengiriman (detik), fitness = 1/objective.
 *
 * WAKTU KOMPUTASI (revisi dosen): dihitung MULAI dari iterasi pertama berjalan.
 *   Inisialisasi populasi dicatat terpisah, pencetakan ke terminal TIDAK ada di dalam
 *   penghitung waktu, ada pemanasan JIT sebelum pengukuran, dan jumlah evaluasi (NFE)
 *   serta waktu CPU dilaporkan sebagai pembanding yang tidak bergantung beban komputer.
 *
 * ASUMSI MODEL (mengikuti contoh kode ACO vs ABC):
 *   K=1 van, M=1 drone, beberapa sortie berurutan; 1 pelanggan per sortie.
 *   Launch/rendezvous di pelanggan yang dilayani van. Kecepatan van/drone 40/60 km/jam.
 *   Persiapan drone dapat overlap dengan pelayanan van, tanpa time window.
 */
import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class VDRPMDPC_GWO_BA {
    static final Locale LOCALE = Locale.US;
    // ================== GANTI DATASET DI SINI SAJA ==================
    static final String DATASET = "Semi-Urban_100";
    // Pilihan: "Semi-Urban_20", "Semi-Urban_40", "Semi-Urban_60", "Semi-Urban_100",
    //          "Urban_40", "Urban_60", "Urban_100"
    // ================================================================
    static final int[] POPULATIONS = {20, 30, 50};
    static final String[] ALGORITHMS = {"GWO", "BA"};
    static final int[] DEMAND_20 = {0,3,4,3,3,1,3,5,5,19,3,6,16,6,8,4,12,3,9,5,5};
    static final int[] DEMAND_40 = {0,3,4,3,3,1,3,5,5,19,3,6,16,6,8,4,12,3,9,5,5,6,4,4,2,2,3,2,4,2,4,1,5,4,12,5,4,4,3,6,3};
    static final int[] DEMAND_60 = {0,4,4,2,8,5,5,4,1,5,3,20,1,2,3,8,3,1,5,11,1,6,5,3,5,4,5,6,10,3,15,4,6,6,6,3,5,1,6,5,1,6,11,18,4,3,1,10,10,7,6,2,6,6,2,2,2,6,6,3,2};
    static final int[] DEMAND_100 = {0,3,4,3,3,1,3,5,5,19,3,6,16,6,8,4,12,3,9,5,5,6,4,4,2,2,3,2,4,2,4,1,5,4,12,5,4,4,3,6,3,4,4,2,8,5,5,4,1,5,3,20,1,2,3,8,3,1,5,11,1,6,5,3,5,4,5,6,10,3,15,4,6,6,6,3,5,1,6,5,1,6,11,18,4,3,1,10,10,7,6,2,6,6,2,2,2,6,6,3,2};
    static final int[] DEMAND = chooseDemand(DATASET);
    static final int N = DEMAND.length - 1, POINTS = N + 1;

    static int[] chooseDemand(String dataset) {
        return switch (dataset) {
            case "Semi-Urban_20" -> DEMAND_20;
            case "Semi-Urban_40", "Urban_40" -> DEMAND_40;
            case "Semi-Urban_60", "Urban_60" -> DEMAND_60;
            case "Semi-Urban_100", "Urban_100" -> DEMAND_100;
            default -> throw new IllegalArgumentException("Dataset tidak dikenal: " + dataset);
        };
    }
    static final double VAN_KMH = 40.0, DRONE_KMH = 60.0;
    static final double VAN_CAPACITY = 705.0, DRONE_CAPACITY = 6.0;
    static final double VAN_SERVICE = 300.0, DRONE_SERVICE = 30.0;
    static final double PREPARATION = 300.0, LAUNCH = 20.0, LANDING = 33.33;
    static final double EPS = 1e-9;
    static final boolean SANITIZE_DRONE_DISTANCE = true; // jarak drone (garis lurus) tidak boleh > jarak jalan van
    static double[][] VAN;
    static double[][] DRONE;
    static int sanitizedPairs = 0;

    static double battery = 1080.0;
    static int maxIterations = 100, runs = 10;
    static boolean detailMode = false, multiMode = false;
    static int seedValue = 1;
    static String outputSuffix = "_" + N;

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--pilot" -> { maxIterations = 5; runs = 2; outputSuffix = "_" + N + "_pilot"; }
                case "--detail" -> detailMode = true;
                case "--multi" -> multiMode = true;
                case "--iter" -> {
                    if (++i >= args.length) throw new IllegalArgumentException("Nilai --iter belum diisi");
                    maxIterations = Integer.parseInt(args[i]);
                    outputSuffix = "_" + N + "_iter" + maxIterations;
                }
                case "--seed" -> {
                    if (++i >= args.length) throw new IllegalArgumentException("Nilai --seed belum diisi");
                    seedValue = Integer.parseInt(args[i]);
                }
                case "--battery" -> {
                    if (++i >= args.length) throw new IllegalArgumentException("Nilai --battery belum diisi");
                    battery = Double.parseDouble(args[i]);
                }
                default -> throw new IllegalArgumentException("Argumen tidak dikenal: " + args[i]);
            }
        }
        if (battery != 1080.0 && battery != 1680.0)
            throw new IllegalArgumentException("Pilih --battery 1080 atau --battery 1680");
        VAN = readDistanceMatrix("Van_" + DATASET + ".csv");
        DRONE = readDistanceMatrix("Drone_" + DATASET + ".csv");
        validateData();
        int totalDemand = 0, eligible = 0;
        for (int i = 1; i <= N; i++) {
            totalDemand += DEMAND[i];
            if (DEMAND[i] <= DRONE_CAPACITY) eligible++;
        }
        StringBuilder fullLog = new StringBuilder();
        String headerText = String.format(LOCALE,
                "PENGUJIAN GWO vs BA | VDRPMDPC %s%n" +
                "=============================================================%n" +
                "Pelanggan: %d | Matriks: %dx%d | Total demand: %d kg%n" +
                "Layak kapasitas drone: %d/%d (%.2f%%), belum tentu layak baterai%n" +
                "K=1, M=1 (sortie berurutan) | Baterai: %.0f s%n" +
                "Kecepatan van/drone: %.0f/%.0f km/jam [ASUMSI kode asal]%n" +
                "Populasi: %s | Iterasi: %d | Run: %s%n" +
                "Fitness=1/Objective; %s%n",
                DATASET, N, POINTS, POINTS, totalDemand, eligible, N, 100.0 * eligible / N,
                battery, VAN_KMH, DRONE_KMH, populationText(), maxIterations,
                multiMode ? String.valueOf(runs) : "1 (seed " + seedValue + ")",
                multiMode ? "pemenang berdasarkan mean objective TERKECIL."
                          : "best solusi = objective TERKECIL selama pencarian.");
        fullLog.append(headerText);
        System.out.print(headerText);
        if (sanitizedPairs > 0) {
            String w = String.format(LOCALE, "PERINGATAN DATA: %d pasangan titik punya jarak drone%n> jarak jalan van; dikoreksi jadi sama dengan jarak van.%n", sanitizedPairs);
            fullLog.append(w); System.out.print(w);
        }
        if (maxIterations != 100 || (multiMode && runs != 10)) {
            fullLog.append("MODE PILOT: bukan hasil pengujian utama!\n");
            System.out.println("MODE PILOT: bukan hasil pengujian utama!");
        }

        warmup();
        if (detailMode) { runDetail(); return; }
        if (!multiMode) { runSingle(fullLog); return; }

        ArrayList<RunRecord> records = new ArrayList<>();
        ArrayList<String> convergence = new ArrayList<>();
        convergence.add("instans,algoritma,populasi,run,iterasi,best_objective_detik");
        for (int population : POPULATIONS) {
            for (int seed = 1; seed <= runs; seed++) {
                for (String algorithm : ALGORITHMS) {
                    SearchBase search = algorithm.equals("GWO")
                            ? new GWO(population, maxIterations, seed)
                            : new BA(population, maxIterations, seed);
                    Candidate best = search.optimize();
                    double elapsed = search.iterSeconds();
                    Eval result = best.evaluation;
                    if (!result.feasible || !Double.isFinite(result.objective) || result.objective <= 0)
                        throw new IllegalStateException("Tidak ada solusi feasible: " + algorithm);
                    records.add(new RunRecord(algorithm, population, seed, result.objective,
                            1.0 / result.objective, elapsed, search.initSeconds(), search.cpuSeconds(),
                            search.evaluations(), search.repairedSolutions, result));
                    if (algorithm.equals("GWO") && seed == 1) {
                        String section = String.format(LOCALE, "%n--- POPULASI %d ---%n", population);
                        fullLog.append(section);
                        System.out.print(section);
                    }
                    String runLine = String.format(LOCALE,
                            "%-3s | pop=%2d | run=%2d | obj=%9.2f s | fit=%.10f | %7.4f s%n",
                            algorithm, population, seed, result.objective, 1.0 / result.objective, elapsed);
                    fullLog.append(runLine);
                    System.out.print(runLine);
                    double[] history = search.history();
                    for (int iteration = 0; iteration < history.length; iteration++)
                        convergence.add(String.format(LOCALE, "%s,%s,%d,%d,%d,%.8f",
                                DATASET, algorithm, population, seed, iteration + 1, history[iteration]));
                }
            }
        }
        writeRaw(records);
        writeSummary(records);
        writeBestConfiguration(records);
        Files.write(outputPath("konvergensi" + outputSuffix + ".csv"), convergence, StandardCharsets.UTF_8);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8)) {
            printSummary(records, capture);
            printBestRoutes(records, capture);
            printWinnerSummary(records, capture);
        }
        ByteArrayOutputStream extra = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(extra, true, StandardCharsets.UTF_8)) {
            capture.printf(LOCALE, "TABEL TAMBAHAN | %s | validasi waktu komputasi dan rincian per run%n", DATASET);
            printPerRunTables(records, capture);
            printTimingTable(records, capture);
        }
        Files.writeString(outputPath("validasi_waktu" + outputSuffix + ".txt"), extra.toString(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        String summaryText = buffer.toString(StandardCharsets.UTF_8);
        System.out.print(summaryText);
        fullLog.append(summaryText);
        String footer = String.format(LOCALE,
                "%nFile disimpan di folder hasil_%d:%n" +
                "  hasil_run%s.csv, rekap%s.csv%n" +
                "  tabel2_terbaik%s.csv, konvergensi%s.csv%n" +
                "  PENGUJIAN GWO vs BA%s.txt%n" +
                "  validasi_waktu%s.txt%n" +
                "Catatan: waktu komputasi dihitung mulai iterasi berjalan%n" +
                "(tanpa inisialisasi dan pencetakan) dan bergantung pada%n" +
                "spesifikasi komputer serta beban sistem.%n",
                N, outputSuffix, outputSuffix, outputSuffix, outputSuffix, outputSuffix, outputSuffix);
        fullLog.append(footer);
        System.out.print(footer);
        Path logPath = outputPath("PENGUJIAN GWO vs BA" + outputSuffix + ".txt");
        Files.writeString(logPath, fullLog.toString(), StandardCharsets.UTF_8);
    }

    static String populationText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < POPULATIONS.length; i++) sb.append(i > 0 ? ", " : "").append(POPULATIONS[i]);
        return sb.toString();
    }

    // =====================================================================
    // MODE UTAMA: 1 RUN PER POPULASI, TABEL PER ITERASI
    // =====================================================================
    static void emit(StringBuilder sb, String fmt, Object... a) {
        String t = String.format(LOCALE, fmt, a);
        sb.append(t); System.out.print(t);
    }
    static String center(String t, int w) {
        if (t.length() >= w) return t;
        int left = (w - t.length()) / 2;
        return " ".repeat(left) + t + " ".repeat(w - t.length() - left);
    }
    static String routeText(Eval e) {
        StringBuilder r = new StringBuilder();
        for (int c : e.vanRoute) r.append(r.length() > 0 ? " " : "").append(c);
        return r.toString();
    }
    static String sortieText(Eval e) {
        StringBuilder r = new StringBuilder();
        for (Sortie x : e.sorties) r.append(r.length() > 0 ? ";" : "").append(x.launch).append(">").append(x.customer).append(">").append(x.recovery);
        return r.toString();
    }
    static String winnerLabel(double g, double b) { return Math.abs(g - b) < 1e-8 ? "SERI" : g < b ? "GWO" : "BA"; }

    /** Pembanding: semua pelanggan dilayani van saja dengan urutan nearest neighbour. */
    static double vanOnlyBaseline() {
        int[] order = new int[N]; boolean[] used = new boolean[POINTS]; int cur = 0;
        for (int k = 0; k < N; k++) {
            int b = -1;
            for (int j = 1; j <= N; j++) if (!used[j] && (b < 0 || VAN[cur][j] < VAN[cur][b])) b = j;
            used[b] = true; order[k] = b; cur = b;
        }
        return decode(order, new boolean[POINTS], new byte[POINTS]).eval.objective;
    }

    /** Audit independen: memeriksa constraint langsung dari rute van dan daftar sortie. */
    static List<String> audit(Eval e) {
        List<String> bad = new ArrayList<>();
        List<Integer> r = e.vanRoute;
        if (r.get(0) != 0 || r.get(r.size() - 1) != 0) bad.add("rute van tidak mulai/selesai di depot");
        int[] cnt = new int[POINTS], idx = new int[POINTS];
        Arrays.fill(idx, -1);
        for (int i = 1; i < r.size() - 1; i++) { cnt[r.get(i)]++; idx[r.get(i)] = i; }
        List<Sortie> ss = new ArrayList<>(e.sorties);
        ss.sort(Comparator.comparingInt(x -> idx[x.launch]));
        int prevRecovery = -1;
        for (Sortie so : ss) {
            cnt[so.customer]++;
            if (DEMAND[so.customer] > DRONE_CAPACITY) bad.add("kapasitas drone dilampaui: pelanggan " + so.customer);
            if (idx[so.launch] < 1 || idx[so.recovery] < 1) bad.add("launch/rendezvous bukan titik rute van: " + so);
            else if (idx[so.launch] >= idx[so.recovery]) bad.add("rendezvous tidak setelah launch: " + so);
            if (missionDuration(so.launch, so.customer, so.recovery) > battery + EPS) bad.add("baterai habis: " + so);
            if (idx[so.launch] < prevRecovery) bad.add("sortie tumpang tindih: " + so);
            prevRecovery = idx[so.recovery];
        }
        double load = 0;
        for (int c = 1; c <= N; c++) { if (cnt[c] != 1) bad.add("pelanggan " + c + " dilayani " + cnt[c] + "x"); load += DEMAND[c]; }
        if (load > VAN_CAPACITY) bad.add("kapasitas van dilampaui");
        return bad;
    }

    /** Menghitung ulang objective dari rute dan sortie tersimpan (jalur kode terpisah dari decode). */
    static double recomputeObjective(Eval e) {
        List<Integer> r = e.vanRoute; int L = r.size();
        Map<Integer, Sortie> launchAt = new HashMap<>(), recoverAt = new HashMap<>();
        for (Sortie so : e.sorties) {
            for (int i = 1; i < L - 1; i++) {
                if (r.get(i) == so.launch) launchAt.put(i, so);
                if (r.get(i) == so.recovery) recoverAt.put(i, so);
            }
        }
        double dep = 0, landing = 0;
        for (int i = 1; i < L; i++) {
            double arrival = dep + VAN[r.get(i - 1)][r.get(i)] * 3600.0 / VAN_KMH;
            double ready = arrival + (i < L - 1 ? VAN_SERVICE : 0.0), droneFree = 0.0;
            if (recoverAt.containsKey(i)) { ready = Math.max(ready, landing); droneFree = landing; }
            Sortie so = launchAt.get(i);
            if (so != null) {
                double takeoff = Math.max(arrival, droneFree) + PREPARATION + LAUNCH;
                ready = Math.max(ready, takeoff);
                landing = takeoff + (DRONE[so.launch][so.customer] + DRONE[so.customer][so.recovery]) * 3600.0 / DRONE_KMH
                        + DRONE_SERVICE + LANDING;
            }
            dep = ready;
        }
        return dep;
    }

    static void printIterTable(StringBuilder sb, GWO g, BA b) {
        String head1 = "Iterasi | " + center("Objective", 19) + " | " + center("Fitness", 27) + " | " + center("Waktu komputasi", 17);
        String head2 = "        | " + center("GWO", 8) + " | " + center("BA", 8) + " | " + center("GWO", 12) + " | "
                + center("BA", 12) + " | " + center("GWO", 7) + " | " + center("BA", 7);
        String rule = "--------+" + "-".repeat(21) + "+" + "-".repeat(29) + "+" + "-".repeat(19);
        emit(sb, "%s%n%s%n%s%n", head1, head2, rule);
        for (int i = 0; i < g.trace.length; i++)
            emit(sb, "%7d | %8.2f | %8.2f | %.10f | %.10f | %7.4f | %7.4f%n", i + 1, g.trace[i], b.trace[i],
                    1.0 / g.trace[i], 1.0 / b.trace[i], g.iterElapsed[i], b.iterElapsed[i]);
        emit(sb, "Objective = best-so-far (waktu terkecil selama pencarian, detik).%n");
        emit(sb, "Waktu = komputasi kumulatif sejak iterasi pertama (detik).%n");
    }
    static boolean neverIncreases(double[] t, double initBest) {
        if (t[0] > initBest + 1e-9) return false;
        for (int i = 1; i < t.length; i++) if (t[i] > t[i - 1] + 1e-9) return false;
        return true;
    }
    static int lastImprovement(double[] t, double initBest) {
        int last = t[0] < initBest - 1e-9 ? 1 : 0;
        for (int i = 1; i < t.length; i++) if (t[i] < t[i - 1] - 1e-9) last = i + 1;
        return last;
    }

    static void runSingle(StringBuilder fullLog) throws IOException {
        StringBuilder sb = new StringBuilder();
        double base = vanOnlyBaseline();
        emit(sb, "Pembanding tanpa drone (van saja, nearest neighbour): %.2f detik%n", base);
        int P = POPULATIONS.length;
        GWO[] gs = new GWO[P]; BA[] bs = new BA[P]; Candidate[] gb = new Candidate[P], bb = new Candidate[P];
        ArrayList<String> iterCsv = new ArrayList<>();
        iterCsv.add("instans,populasi,iterasi,objective_gwo,objective_ba,fitness_gwo,fitness_ba,waktu_gwo_detik,waktu_ba_detik");
        ArrayList<RunRecord> records = new ArrayList<>();
        for (int k = 0; k < P; k++) {
            int pop = POPULATIONS[k];
            emit(sb, "%n==================== POPULASI %d ====================%n", pop);
            gs[k] = measureGWO(pop); gb[k] = gs[k].bestSolution;
            bs[k] = measureBA(pop); bb[k] = bs[k].bestSolution;
            printIterTable(sb, gs[k], bs[k]);
            for (int i = 0; i < maxIterations; i++)
                iterCsv.add(String.format(LOCALE, "%s,%d,%d,%.8f,%.8f,%.12f,%.12f,%.8f,%.8f", DATASET, pop, i + 1,
                        gs[k].trace[i], bs[k].trace[i], 1.0 / gs[k].trace[i], 1.0 / bs[k].trace[i],
                        gs[k].iterElapsed[i], bs[k].iterElapsed[i]));
            records.add(new RunRecord("GWO", pop, (int) seedValue, gb[k].objective(), 1.0 / gb[k].objective(), gs[k].iterSeconds(),
                    gs[k].initSeconds(), gs[k].cpuSeconds(), gs[k].evaluations(), gs[k].repairedSolutions, gb[k].evaluation));
            records.add(new RunRecord("BA", pop, (int) seedValue, bb[k].objective(), 1.0 / bb[k].objective(), bs[k].iterSeconds(),
                    bs[k].initSeconds(), bs[k].cpuSeconds(), bs[k].evaluations(), bs[k].repairedSolutions, bb[k].evaluation));
        }

        // ---------------- BEST SOLUSI ----------------
        emit(sb, "%n==================== BEST SOLUSI ====================%n");
        emit(sb, "Hasil akhir tiap populasi (iterasi %d)%n", maxIterations);
        emit(sb, "%s%n", "Populasi | " + center("Objective", 19) + " | " + center("Fitness", 27) + " | " + center("Waktu komputasi", 17));
        emit(sb, "%s%n", "         | " + center("GWO", 8) + " | " + center("BA", 8) + " | " + center("GWO", 12) + " | "
                + center("BA", 12) + " | " + center("GWO", 7) + " | " + center("BA", 7));
        emit(sb, "---------+" + "-".repeat(21) + "+" + "-".repeat(29) + "+" + "-".repeat(18) + "%n");
        StringBuilder win = new StringBuilder();
        int bestG = 0, bestB = 0;
        for (int k = 0; k < P; k++) {
            emit(sb, "%8d | %8.2f | %8.2f | %.10f | %.10f | %7.4f | %7.4f%n", POPULATIONS[k], gb[k].objective(), bb[k].objective(),
                    1.0 / gb[k].objective(), 1.0 / bb[k].objective(), gs[k].iterSeconds(), bs[k].iterSeconds());
            win.append(POPULASI_LABEL(POPULATIONS[k])).append(winnerLabel(gb[k].objective(), bb[k].objective())).append(k < P - 1 ? ", " : "");
            if (gb[k].objective() < gb[bestG].objective()) bestG = k;
            if (bb[k].objective() < bb[bestB].objective()) bestB = k;
        }
        emit(sb, "Unggul per populasi (objective terkecil): %s%n", win);
        emit(sb, "%nBest solusi = objective terkecil dari ketiga populasi.%n");
        emit(sb, "%nBest solusi GWO%n");
        emit(sb, "  Populasi         : %d (ditemukan pada iterasi %d)%n", POPULATIONS[bestG], lastImprovement(gs[bestG].trace, gs[bestG].initBest));
        emit(sb, "  Objective        : %.2f detik (%.2f menit)%n", gb[bestG].objective(), gb[bestG].objective() / 60);
        emit(sb, "  Fitness          : %.10f%n", 1.0 / gb[bestG].objective());
        emit(sb, "  Waktu komputasi  : %.4f detik%n", gs[bestG].iterSeconds());
        emit(sb, "%nBest solusi BA%n");
        emit(sb, "  Populasi         : %d (ditemukan pada iterasi %d)%n", POPULATIONS[bestB], lastImprovement(bs[bestB].trace, bs[bestB].initBest));
        emit(sb, "  Objective        : %.2f detik (%.2f menit)%n", bb[bestB].objective(), bb[bestB].objective() / 60);
        emit(sb, "  Fitness          : %.10f%n", 1.0 / bb[bestB].objective());
        emit(sb, "  Waktu komputasi  : %.4f detik%n", bs[bestB].iterSeconds());
        emit(sb, "%nAlgoritma dengan objective terkecil: %s%n", winnerLabel(gb[bestG].objective(), bb[bestB].objective()));

        // ---------------- RUTE TERBAIK ----------------
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8)) { printBestRoutes(records, capture); }
        String routes = buffer.toString(StandardCharsets.UTF_8);
        sb.append(routes); System.out.print(routes);

        // ---------------- UJI KONVERGENSI DAN KEBENARAN ----------------
        emit(sb, "%n=========== UJI KONVERGENSI DAN KEBENARAN ===========%n");
        emit(sb, "Algo | Pop | Awal (s) | Akhir (s) | Turun | Iter.akhir | Tak naik | Audit%n");
        emit(sb, "-----+-----+----------+-----------+-------+------------+----------+------%n");
        boolean allOk = true;
        for (int k = 0; k < P; k++) for (int a = 0; a < 2; a++) {
            SearchBase sbse = a == 0 ? gs[k] : bs[k];
            Candidate best = a == 0 ? gb[k] : bb[k];
            boolean mono = neverIncreases(sbse.trace, sbse.initBest);
            List<String> bad = audit(best.evaluation);
            double again = recomputeObjective(best.evaluation);
            boolean same = Math.abs(again - best.objective()) < 1e-6;
            boolean ok = mono && bad.isEmpty() && same;
            allOk &= ok;
            emit(sb, "%-4s | %3d | %8.2f | %9.2f | %4.1f%% | %10d | %-8s | %s%n", a == 0 ? "GWO" : "BA", POPULATIONS[k],
                    sbse.initBest, best.objective(), 100 * (sbse.initBest - best.objective()) / sbse.initBest,
                    lastImprovement(sbse.trace, sbse.initBest), mono ? "YA" : "TIDAK",
                    bad.isEmpty() && same ? "LOLOS" : "GAGAL " + bad + (same ? "" : " selisih objective"));
        }
        emit(sb, "Tak naik = best-so-far tidak pernah naik. Audit = semua pelanggan dilayani%n");
        emit(sb, "tepat 1x, kapasitas, baterai, jadwal sortie, dan objective dihitung ulang.%n");
        emit(sb, "Iter.akhir = iterasi terakhir yang masih menurunkan objective%n");
        emit(sb, "(jika mendekati %d, pencarian belum konvergen).%n", maxIterations);
        emit(sb, "Kesimpulan uji: %s%n", allOk ? "SEMUA LOLOS" : "ADA YANG GAGAL");

        // ---------------- FILE ----------------
        ArrayList<String> sol = new ArrayList<>();
        sol.add("instans,algoritma,populasi,objective_detik,fitness,rute_van,sortie_drone(launch>pelanggan>rendezvous),status_di_populasi,best_solusi_algoritma");
        for (int ri = 0; ri < records.size(); ri++) {
            RunRecord rr = records.get(ri);
            int pk = ri / 2;                                   // indeks populasi (urutan GWO lalu BA)
            String popWinner = winnerLabel(gb[pk].objective(), bb[pk].objective());
            String isWinner = popWinner.equals("SERI") ? "SERI" : popWinner.equals(rr.algorithm()) ? "MENANG" : "KALAH";
            boolean isBest = rr.algorithm().equals("GWO") ? pk == bestG : pk == bestB;
            StringBuilder route = new StringBuilder(), so = new StringBuilder();
            for (int c : rr.best().vanRoute) route.append(route.length() > 0 ? " " : "").append(c);
            for (Sortie x : rr.best().sorties) so.append(so.length() > 0 ? ";" : "").append(x.launch).append(">").append(x.customer).append(">").append(x.recovery);
            sol.add(String.format(LOCALE, "%s,%s,%d,%.8f,%.12f,%s,%s,%s,%s", DATASET, rr.algorithm(), rr.population(), rr.objective(), rr.fitness(), route, so,
                    isWinner, isBest ? "YA" : "-"));
        }
        Files.write(outputPath("iterasi" + outputSuffix + ".csv"), iterCsv, StandardCharsets.UTF_8);
        Files.write(outputPath("solusi_terbaik" + outputSuffix + ".csv"), sol, StandardCharsets.UTF_8);
        String overall = winnerLabel(gb[bestG].objective(), bb[bestB].objective());
        ArrayList<String> bestCsv = new ArrayList<>();
        bestCsv.add("peringkat,algoritma,keterangan,populasi,iterasi_ditemukan,objective_detik,objective_menit,fitness,waktu_komputasi_detik,rute_van,sortie_drone(launch>pelanggan>rendezvous)");
        String lineG = String.format(LOCALE, "%s,%d,%d,%.8f,%.4f,%.12f,%.8f,%s,%s", "GWO", POPULATIONS[bestG],
                lastImprovement(gs[bestG].trace, gs[bestG].initBest), gb[bestG].objective(), gb[bestG].objective() / 60,
                1.0 / gb[bestG].objective(), gs[bestG].iterSeconds(), routeText(gb[bestG].evaluation), sortieText(gb[bestG].evaluation));
        String lineB = String.format(LOCALE, "%s,%d,%d,%.8f,%.4f,%.12f,%.8f,%s,%s", "BA", POPULATIONS[bestB],
                lastImprovement(bs[bestB].trace, bs[bestB].initBest), bb[bestB].objective(), bb[bestB].objective() / 60,
                1.0 / bb[bestB].objective(), bs[bestB].iterSeconds(), routeText(bb[bestB].evaluation), sortieText(bb[bestB].evaluation));
        // lineX: "ALGORITMA,populasi,..." -> disisipkan peringkat dan keterangan setelah nama algoritma
        String gRest = lineG.substring(lineG.indexOf(',') + 1), bRest = lineB.substring(lineB.indexOf(',') + 1);
        String first = overall.equals("BA") ? "BA" : "GWO";
        String gKet = overall.equals("GWO") ? "UNGGUL (objective terkecil)" : overall.equals("SERI") ? "SERI" : "TIDAK UNGGUL";
        String bKet = overall.equals("BA") ? "UNGGUL (objective terkecil)" : overall.equals("SERI") ? "SERI" : "TIDAK UNGGUL";
        String gRow = "GWO," + gKet + "," + gRest, bRow = "BA," + bKet + "," + bRest;
        if (first.equals("BA")) { bestCsv.add("1," + bRow); bestCsv.add("2," + gRow); }
        else if (overall.equals("GWO")) { bestCsv.add("1," + gRow); bestCsv.add("2," + bRow); }
        else { bestCsv.add("1," + gRow); bestCsv.add("1," + bRow); }
        Files.write(outputPath("best_solusi" + outputSuffix + ".csv"), bestCsv, StandardCharsets.UTF_8);
        emit(sb, "%nFile disimpan di folder hasil_%d:%n  iterasi%s.csv, solusi_terbaik%s.csv%n  best_solusi%s.csv, PENGUJIAN GWO vs BA%s.txt%n", N, outputSuffix, outputSuffix, outputSuffix, outputSuffix);
        emit(sb, "Catatan waktu komputasi: dihitung mulai iterasi berjalan (tanpa%ninisialisasi dan pencetakan), setelah pemanasan JIT. Tiap waktu adalah%nyang tercepat dari %d pengulangan identik (seed sama, hasil sama).%nWaktu bergantung pada komputer Anda.%n", TIMING_REPEATS);
        fullLog.append(sb);
        Files.writeString(outputPath("PENGUJIAN GWO vs BA" + outputSuffix + ".txt"), fullLog.toString(), StandardCharsets.UTF_8);
    }
    static String POPULASI_LABEL(int pop) { return pop + ": "; }

    /**
     * Pemanasan JIT berdasarkan waktu: kedua algoritma dijalankan pada tiap ukuran populasi
     * (iterasi sebenarnya, maks 100) berulang-ulang sampai minimal WARMUP_SECONDS detik, dan
     * hasilnya dibuang. Dengan begitu kompilasi JIT sudah selesai sebelum pengukuran dimulai,
     * sehingga run yang diukur pertama tidak terlihat lebih lambat dari yang lain.
     */
    static final double WARMUP_SECONDS = 3.0;
    static void warmup() {
        int it = Math.min(100, maxIterations);
        long t0 = System.nanoTime();
        int round = 0;
        do {
            for (int pop : POPULATIONS) {
                new GWO(pop, it, 900 + round).optimize();
                new BA(pop, it, 900 + round).optimize();
            }
            round++;
        } while ((System.nanoTime() - t0) / 1e9 < WARMUP_SECONDS && round < 500);
    }

    /** Jumlah pengulangan identik (seed sama) untuk pengukuran waktu; yang tercepat dilaporkan. */
    static final int TIMING_REPEATS = 3;
    static GWO measureGWO(int pop) {
        GWO best = null;
        for (int r = 0; r < TIMING_REPEATS; r++) {
            System.gc();
            GWO g = new GWO(pop, maxIterations, seedValue); g.optimize();
            if (best != null && Math.abs(g.bestSolution.objective() - best.bestSolution.objective()) > 1e-9)
                throw new IllegalStateException("Hasil pengulangan tidak identik (GWO)");
            if (best == null || g.iterSeconds() < best.iterSeconds()) best = g;
        }
        return best;
    }
    static BA measureBA(int pop) {
        BA best = null;
        for (int r = 0; r < TIMING_REPEATS; r++) {
            System.gc();
            BA b = new BA(pop, maxIterations, seedValue); b.optimize();
            if (best != null && Math.abs(b.bestSolution.objective() - best.bestSolution.objective()) > 1e-9)
                throw new IllegalStateException("Hasil pengulangan tidak identik (BA)");
            if (best == null || b.iterSeconds() < best.iterSeconds()) best = b;
        }
        return best;
    }

    // =====================================================================
    // DATASET
    // =====================================================================
    static double[][] readDistanceMatrix(String fileName) throws IOException {
        Path path = Path.of(fileName);
        if (!Files.exists(path)) {
            Path dataFolder = Path.of("Data", fileName);
            if (Files.exists(dataFolder)) path = dataFolder;
        }
        if (!Files.exists(path)) {
            throw new FileNotFoundException("Dataset tidak ditemukan: " + fileName
                    + "\nLetakkan file CSV satu folder dengan VDRPMDPC_GWO_BA.java atau dalam folder Data/.");
        }
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        if (lines.size() < POINTS + 2) {
            throw new IOException("Format CSV tidak sesuai (harus ada 2 baris header dan " + POINTS + " baris data): " + fileName);
        }
        double[][] matrix = new double[POINTS][POINTS];
        for (int i = 0; i < POINTS; i++) {
            String[] fields = lines.get(i + 2).split(";", -1);
            if (fields.length < POINTS + 2) {
                throw new IOException("Jumlah kolom tidak sesuai pada " + fileName + ", baris " + (i + 3));
            }
            for (int j = 0; j < POINTS; j++) {
                String value = fields[j + 2].trim().replace(",", ".");
                try {
                    matrix[i][j] = Double.parseDouble(value);
                } catch (NumberFormatException ex) {
                    throw new IOException("Nilai jarak bukan angka pada " + fileName
                            + ", baris " + (i + 3) + ", kolom " + (j + 3) + ": " + value, ex);
                }
            }
        }
        return matrix;
    }

    static void validateData() {
        if (DEMAND.length != POINTS || VAN.length != POINTS || DRONE.length != POINTS)
            throw new IllegalStateException("Jumlah baris/demand dataset tidak sesuai " + POINTS + " titik");
        int total = 0;
        for (int i = 0; i < POINTS; i++) {
            if (VAN[i].length != POINTS || DRONE[i].length != POINTS)
                throw new IllegalStateException("Matriks tidak " + POINTS + "x" + POINTS + ", baris " + i);
            if (DEMAND[i] < 0) throw new IllegalStateException("Demand negatif");
            total += DEMAND[i];
            for (int j = 0; j < POINTS; j++)
                if (!Double.isFinite(VAN[i][j]) || VAN[i][j] < 0 ||
                    !Double.isFinite(DRONE[i][j]) || DRONE[i][j] < 0)
                    throw new IllegalStateException("Jarak tidak valid: " + i + "," + j);
        }
        for (int i = 0; i < POINTS; i++) for (int j = i + 1; j < POINTS; j++)
            if (DRONE[i][j] > VAN[i][j] + EPS) {
                sanitizedPairs++;
                if (SANITIZE_DRONE_DISTANCE) { DRONE[i][j] = VAN[i][j]; DRONE[j][i] = VAN[i][j]; }
            }
        if (total > VAN_CAPACITY)
            throw new IllegalStateException("Total muatan yang dibawa van dari depot > kapasitas van");
    }

    // =====================================================================
    // MODEL: SOLUSI, CONSTRAINT, OBJECTIVE
    // =====================================================================
    static class Sortie {
        final int launch, customer, recovery, launchIndex, recoveryIndex;
        final double duration;
        Sortie(int l, int c, int r, int li, int ri, double duration) {
            launch = l; customer = c; recovery = r; launchIndex = li; recoveryIndex = ri; this.duration = duration;
        }
        public String toString() { return launch + " -> " + customer + " -> " + recovery; }
    }
    static class Eval {
        final boolean feasible;
        final double objective;
        final List<Integer> vanRoute;
        final List<Sortie> sorties;
        Eval(boolean ok, double time, List<Integer> route, List<Sortie> missions) {
            feasible = ok; objective = time; vanRoute = route; sorties = missions;
        }
    }
    static class Candidate {
        final int[] order;            // permutasi semua pelanggan, 1..N
        final boolean[] drone;        // pilihan penugasan drone per pelanggan
        final byte[] anchor;          // variasi titik launch/rendezvous 0,1,2
        Eval evaluation;
        Candidate(int[] o, boolean[] d, byte[] a) { order = o; drone = d; anchor = a; }
        Candidate copy() {
            Candidate c = new Candidate(order.clone(), drone.clone(), anchor.clone());
            c.evaluation = evaluation;
            return c;
        }
        double objective() { return evaluation.objective; }
    }
    static double missionDuration(int launch, int customer, int recovery) {
        return PREPARATION + LAUNCH + DRONE_SERVICE + LANDING
                + DRONE[launch][customer] * 3600.0 / DRONE_KMH
                + DRONE[customer][recovery] * 3600.0 / DRONE_KMH;
    }
    static Eval invalid() { return new Eval(false, Double.POSITIVE_INFINITY, List.of(), List.of()); }

    /** Hasil satu kali dekode: solusi feasible, atau pelanggan drone yang melanggar constraint. */
    static final class Decoded {
        final Eval eval; final int reject;
        Decoded(Eval e, int r) { eval = e; reject = r; }
    }

    /**
     * PEMERIKSAAN CONSTRAINT + OBJECTIVE (satu kali dekode, tanpa perbaikan).
     * Constraint yang diperiksa: rute van mulai/selesai di depot, tiap pelanggan dilayani tepat
     * sekali, drone punya titik launch dan rendezvous pada rute van, launch sebelum rendezvous,
     * sortie tidak tumpang tindih (1 drone), baterai tiap sortie, kapasitas drone dan kapasitas van.
     * Jika sebuah sortie melanggar, pelanggan itu dikembalikan (reject) agar dapat diperbaiki.
     */
    static Decoded decode(int[] order, boolean[] chosen, byte[] anchor) {
        ArrayList<Integer> route = new ArrayList<>(N + 2);
        route.add(0);
        for (int c : order) if (!chosen[c]) route.add(c);
        route.add(0);
        int[] vanIndex = new int[POINTS];
        Arrays.fill(vanIndex, -1);
        for (int i = 1; i < route.size() - 1; i++) vanIndex[route.get(i)] = i;
        ArrayList<Sortie> missions = new ArrayList<>();
        int previousRecoveryIndex = -1;
        for (int p = 0; p < N; p++) {
            int c = order[p];
            if (!chosen[c]) continue;
            int left = -1, right = -1;
            for (int k = p - 1; k >= 0; k--) if (!chosen[order[k]]) { left = order[k]; break; }
            for (int k = p + 1; k < N; k++) if (!chosen[order[k]]) { right = order[k]; break; }
            if (left < 0 || right < 0) return new Decoded(null, c);
            int li = vanIndex[left], ri = vanIndex[right];
            int mode = Byte.toUnsignedInt(anchor[c]) % 3;
            if (mode == 1 && li > 1) li--;
            if (mode == 2 && ri < route.size() - 2) ri++;
            left = route.get(li); right = route.get(ri);
            double duration = missionDuration(left, c, right);
            if (li < 1 || ri >= route.size() - 1 || li >= ri ||
                li < previousRecoveryIndex || duration > battery + EPS)
                return new Decoded(null, c);
            missions.add(new Sortie(left, c, right, li, ri, duration));
            previousRecoveryIndex = ri;
        }
        // Semua pelanggan dilayani tepat sekali, dan muatan total <= kapasitas van.
        boolean[] served = new boolean[POINTS];
        int load = 0;
        for (int i = 1; i < route.size() - 1; i++) {
            int c = route.get(i);
            if (served[c]) return new Decoded(invalid(), -1);
            served[c] = true;
        }
        for (Sortie s : missions) {
            if (served[s.customer]) return new Decoded(invalid(), -1);
            served[s.customer] = true;
            if (DEMAND[s.customer] > DRONE_CAPACITY) return new Decoded(invalid(), -1);
        }
        for (int c = 1; c <= N; c++) { if (!served[c]) return new Decoded(invalid(), -1); load += DEMAND[c]; }
        if (load > VAN_CAPACITY) return new Decoded(invalid(), -1);
        // Simulasi jadwal van dan drone (sinkronisasi launch/rendezvous).
        Sortie active = null;
        double droneReady = 0.0, departure = 0.0;
        int previous = 0;
        for (int idx = 1; idx < route.size(); idx++) {
            int node = route.get(idx);
            double arrival = departure + VAN[previous][node] * 3600.0 / VAN_KMH;
            double ready = arrival + (node == 0 ? 0.0 : VAN_SERVICE);
            double droneAvailable = 0.0;
            if (active != null && active.recoveryIndex == idx) {
                ready = Math.max(ready, droneReady);   // van menunggu drone mendarat
                droneAvailable = droneReady;
                active = null;
            }
            for (Sortie s : missions) if (s.launchIndex == idx) {
                if (active != null) return new Decoded(invalid(), -1);
                // Persiapan dimulai setelah van tiba DAN drone (sortie sebelumnya) sudah kembali.
                double prepStart = Math.max(arrival, droneAvailable);
                double droneDeparture = prepStart + PREPARATION + LAUNCH;
                ready = Math.max(ready, droneDeparture);
                droneReady = droneDeparture
                        + DRONE[s.launch][s.customer] * 3600.0 / DRONE_KMH
                        + DRONE_SERVICE
                        + DRONE[s.customer][s.recovery] * 3600.0 / DRONE_KMH + LANDING;
                active = s;
            }
            departure = ready;
            previous = node;
        }
        if (active != null || !Double.isFinite(departure) || departure <= 0) return new Decoded(invalid(), -1);
        return new Decoded(new Eval(true, departure, route, missions), -1);
    }

    static boolean[] effectiveChoice(Candidate c) {
        boolean[] chosen = c.drone.clone();
        for (int i = 1; i <= N; i++) if (DEMAND[i] > DRONE_CAPACITY) { chosen[i] = false; c.drone[i] = false; }
        return chosen;
    }

    static Candidate randomCandidate(Random rng) {
        int[] order = new int[N]; for (int i = 0; i < N; i++) order[i] = i + 1;
        for (int i = N - 1; i > 0; i--) swap(order, i, rng.nextInt(i + 1));
        boolean[] d = new boolean[POINTS]; byte[] anchor = new byte[POINTS];
        for (int c = 1; c <= N; c++) {
            d[c] = DEMAND[c] <= DRONE_CAPACITY && rng.nextDouble() < 0.28;
            anchor[c] = (byte) rng.nextInt(3);
        }
        return new Candidate(order, d, anchor);
    }
    static void swap(int[] a, int i, int j) { int t = a[i]; a[i] = a[j]; a[j] = t; }

    // =====================================================================
    // DASAR ALGORITMA (pemeriksaan constraint -> perbaikan -> evaluasi, pencatatan waktu)
    // =====================================================================
    static abstract class SearchBase {
        static final ThreadMXBean TMX = ManagementFactory.getThreadMXBean();
        final int population, iterations;
        final Random rng;
        long count = 0, repairedSolutions = 0;
        Candidate bestSolution;       // solusi terbaik hasil optimize()
        final double[] trace;
        long tInit0, tIter0, tIter1, cpu0, cpu1;
        final double[] iterElapsed;   // waktu komputasi kumulatif (detik) sejak iterasi pertama
        // catatan untuk mode --detail (angka saja agar tidak mengganggu waktu)
        final double[] dCoef, dMeanA, dMeanR;
        final int[] dExplore, dExploit, dRepair, dAccept, dLocal;
        int initRepaired; double initBest, initWorst, initMean;

        SearchBase(int p, int it, int seed) {
            population = p; iterations = it; rng = new Random(seed); trace = new double[it]; iterElapsed = new double[it];
            dCoef = new double[it]; dMeanA = new double[it]; dMeanR = new double[it];
            dExplore = new int[it]; dExploit = new int[it]; dRepair = new int[it]; dAccept = new int[it]; dLocal = new int[it];
        }
        void beginInit() { tInit0 = System.nanoTime(); }
        void beginIterations() { tIter0 = System.nanoTime(); cpu0 = TMX.getCurrentThreadCpuTime(); }
        void endIterations() { tIter1 = System.nanoTime(); cpu1 = TMX.getCurrentThreadCpuTime(); }
        double initSeconds() { return (tIter0 - tInit0) / 1e9; }
        double iterSeconds() { return (tIter1 - tIter0) / 1e9; }
        double cpuSeconds() { return (cpu1 - cpu0) / 1e9; }
        public long evaluations() { return count; }
        public double[] history() { return trace.clone(); }
        abstract Candidate optimize();

        /**
         * Pemeriksaan constraint -> (jika tidak feasible) perbaiki solusi -> periksa ulang ->
         * hitung objective dan fitness. Perbaikan: pelanggan drone yang melanggar constraint
         * dikembalikan ke rute van (flag drone = false), diulang sampai feasible.
         */
        Candidate checkRepairEvaluate(Candidate c) {
            boolean repaired = false;
            for (int guard = 0; guard <= 2 * N + 2; guard++) {
                boolean[] chosen = effectiveChoice(c);
                Decoded d = decode(c.order, chosen, c.anchor);
                if (d.reject >= 0) { c.drone[d.reject] = false; repaired = true; continue; }
                if (d.eval.feasible) {
                    c.evaluation = d.eval; count++;
                    if (repaired) repairedSolutions++;
                    return c;
                }
                Arrays.fill(c.drone, false); repaired = true;   // pengaman: semua pelanggan oleh van
            }
            throw new IllegalStateException("Perbaikan solusi gagal");
        }

        // ---------- operator pencarian pada solusi (dipakai kedua algoritma) ----------
        Candidate perturb(Candidate parent, int moves) {
            Candidate c = parent.copy();
            for (int m = 0; m < moves; m++) {
                int i = rng.nextInt(N), j = rng.nextInt(N);
                while (j == i) j = rng.nextInt(N);
                switch (rng.nextInt(5)) {
                    case 0 -> swap(c.order, i, j);
                    case 1 -> {
                        int v = c.order[i];
                        if (i < j) System.arraycopy(c.order, i + 1, c.order, i, j - i);
                        else System.arraycopy(c.order, j, c.order, j + 1, i - j);
                        c.order[j] = v;
                    }
                    case 2 -> { int a = Math.min(i, j), b = Math.max(i, j); while (a < b) swap(c.order, a++, b--); }
                    case 3 -> {
                        int customer = c.order[i];
                        if (DEMAND[customer] <= DRONE_CAPACITY) c.drone[customer] = !c.drone[customer];
                        else swap(c.order, i, j);
                    }
                    case 4 -> {
                        int customer = c.order[i];
                        c.anchor[customer] = (byte) ((Byte.toUnsignedInt(c.anchor[customer]) + 1 + rng.nextInt(2)) % 3);
                        if (!c.drone[customer] && DEMAND[customer] <= DRONE_CAPACITY) c.drone[customer] = true;
                    }
                }
            }
            return c;
        }
        /** Jarak ternormalisasi 0..1 antara dua solusi (urutan kunjungan + penugasan drone). */
        double distance(Candidate a, Candidate b) {
            int od = 0, fd = 0;
            for (int p = 0; p < N; p++) if (a.order[p] != b.order[p]) od++;
            for (int c = 1; c <= N; c++) if (a.drone[c] != b.drone[c]) fd++;
            return 0.5 * od / N + 0.5 * fd / N;
        }
    }

    // =====================================================================
    // GREY WOLF OPTIMIZER  (mengikuti flowchart GWO pada VDRPMDPC)
    // =====================================================================
    static class GWO extends SearchBase {
        Candidate alpha, beta, delta;
        GWO(int p, int it, int seed) { super(p, it, seed); }

        // Tahap GWO:
        // 1. Inisialisasi populasi wolf.
        // 2. Pemeriksaan constraint awal; jika tidak feasible -> perbaiki solusi.
        // 3. Evaluasi objective dan fitness.
        // 4. Urutkan solusi: Alpha, Beta, Delta (3 terbaik), Omega (sisanya).
        // 5. Tiap iterasi, tiap wolf: hitung koefisien (a, A, C) -> hitung jarak ke Alpha/Beta/Delta
        //    -> hitung posisi baru (rata-rata tarikan 3 pemimpin) -> tentukan mode eksplorasi/eksploitasi
        //    -> periksa constraint solusi baru -> perbaiki bila perlu -> hitung ulang objective & fitness.
        // 6. Perbarui Alpha, Beta, Delta. Ulangi sampai iterasi maksimum.
        public Candidate optimize() {
            beginInit();
            Candidate[] wolves = new Candidate[population];
            for (int i = 0; i < population; i++) wolves[i] = checkRepairEvaluate(randomCandidate(rng));   // tahap 1-3
            initRepaired = (int) repairedSolutions;
            double sum = 0; initBest = Double.MAX_VALUE; initWorst = 0;
            for (Candidate w : wolves) { sum += w.objective(); initBest = Math.min(initBest, w.objective()); initWorst = Math.max(initWorst, w.objective()); }
            initMean = sum / population;
            Candidate[] sorted = wolves.clone();                                                     // tahap 4
            Arrays.sort(sorted, Comparator.comparingDouble(Candidate::objective));
            alpha = sorted[0].copy(); beta = sorted[1].copy(); delta = sorted[2].copy();
            beginIterations();                                                                       // === waktu komputasi mulai ===
            for (int iter = 0; iter < iterations; iter++) {
                long repairBefore = repairedSolutions;
                double a = 2.0 * (1.0 - (double) iter / iterations);                                 // koefisien a: 2 -> 0
                int explore = 0, exploit = 0;
                Candidate[] next = new Candidate[population];
                Candidate[] leaders = {alpha, beta, delta};
                for (int i = 0; i < population; i++) {
                    Candidate[] guided = new Candidate[3];
                    int exploringLeaders = 0;
                    for (int k = 0; k < 3; k++) {
                        double A = 2.0 * a * rng.nextDouble() - a;                                   // koefisien A
                        double C = 2.0 * rng.nextDouble();                                           // koefisien C
                        double D = C * distance(wolves[i], leaders[k]);                              // jarak ke pemimpin
                        boolean exploration = Math.abs(A) >= 1.0;                                    // mode pencarian
                        if (exploration) exploringLeaders++;
                        guided[k] = exploration ? moveAway(wolves[i], A, D) : moveToward(wolves[i], leaders[k], A, D);
                    }
                    if (exploringLeaders >= 2) explore++; else exploit++;
                    next[i] = checkRepairEvaluate(combine(guided[0], guided[1], guided[2]));         // posisi baru -> constraint -> evaluasi ulang
                }
                wolves = next;
                for (Candidate w : wolves) updateLeaders(w);                                         // perbarui Alpha, Beta, Delta
                trace[iter] = alpha.objective();
                iterElapsed[iter] = (System.nanoTime() - tIter0) / 1e9;
                dCoef[iter] = a; dExplore[iter] = explore; dExploit[iter] = exploit; dRepair[iter] = (int) (repairedSolutions - repairBefore);
            }
            endIterations();                                                                         // === waktu komputasi selesai ===
            bestSolution = alpha;
            return alpha;
        }

        /** Eksploitasi (|A| < 1): wolf bergerak mendekati pemimpin; porsi yang ditarik = 1 - |A|*D. */
        Candidate moveToward(Candidate wolf, Candidate leader, double A, double D) {
            double f = Math.max(0.05, Math.min(1.0, 1.0 - Math.abs(A) * Math.min(D, 1.0)));
            int len = Math.max(1, (int) Math.round(f * N));
            int start = rng.nextInt(N - len + 1);
            int[] child = new int[N]; boolean[] used = new boolean[POINTS];
            for (int p = start; p < start + len; p++) { child[p] = leader.order[p]; used[leader.order[p]] = true; }
            int pos = 0;
            for (int city : wolf.order) {
                if (used[city]) continue;
                while (pos >= start && pos < start + len) pos++;
                child[pos++] = city;
            }
            Candidate x = new Candidate(child, wolf.drone.clone(), wolf.anchor.clone());
            for (int c = 1; c <= N; c++) if (rng.nextDouble() < f) { x.drone[c] = leader.drone[c]; x.anchor[c] = leader.anchor[c]; }
            // Suku "- A*D" pada persamaan GWO: posisi hasil tarikan digeser sejauh |A|*D (perubahan acak kecil).
            int shift = Math.max(1, (int) Math.round(Math.abs(A) * D * N / 25.0));
            return perturb(x, shift);
        }
        /** Eksplorasi (|A| >= 1): wolf menjauh/mencari area baru dengan perubahan acak sebanyak |A|*D*N/8. */
        Candidate moveAway(Candidate wolf, double A, double D) {
            int moves = Math.max(1, (int) Math.round(Math.abs(A) * D * N / 16.0));
            return perturb(wolf, moves);
        }
        /** Bobot pengaruh pemimpin: Alpha paling dominan, lalu Beta, lalu Delta. */
        static final double W_ALPHA = 0.5, W_BETA = 0.3, W_DELTA = 0.2;
        int pickLeader() {
            double r = rng.nextDouble();
            return r < W_ALPHA ? 0 : r < W_ALPHA + W_BETA ? 1 : 2;
        }
        /**
         * Posisi baru = gabungan tarikan 3 pemimpin (analogi (X1+X2+X3)/3 pada GWO kontinu,
         * dengan bobot Alpha > Beta > Delta): tiap posisi urutan diambil dari salah satu X1/X2/X3
         * menurut bobot; kota yang belum terpakai diisi berdasarkan rata-rata posisinya.
         * Penugasan drone = suara berbobot.
         */
        Candidate combine(Candidate x1, Candidate x2, Candidate x3) {
            Candidate[] xs = {x1, x2, x3};
            double[] pos = new double[POINTS];
            for (Candidate x : xs) for (int p = 0; p < N; p++) pos[x.order[p]] += p;
            int[] order = new int[N]; Arrays.fill(order, -1);
            boolean[] used = new boolean[POINTS];
            for (int p = 0; p < N; p++) {
                int city = xs[pickLeader()].order[p];
                if (!used[city]) { order[p] = city; used[city] = true; }
            }
            ArrayList<Integer> rest = new ArrayList<>();
            for (int c = 1; c <= N; c++) if (!used[c]) { rest.add(c); pos[c] += rng.nextDouble() * 1e-6; }
            rest.sort(Comparator.comparingDouble(c -> pos[c]));
            int r = 0;
            for (int p = 0; p < N; p++) if (order[p] < 0) order[p] = rest.get(r++);
            boolean[] d = new boolean[POINTS]; byte[] an = new byte[POINTS];
            for (int c = 1; c <= N; c++) {
                double vote = (x1.drone[c] ? W_ALPHA : 0) + (x2.drone[c] ? W_BETA : 0) + (x3.drone[c] ? W_DELTA : 0);
                d[c] = vote >= 0.5 - 1e-9;
                an[c] = xs[pickLeader()].anchor[c];
            }
            return new Candidate(order, d, an);
        }
        void updateLeaders(Candidate c) {
            double o = c.objective();
            if (o + EPS < alpha.objective()) { delta = beta; beta = alpha; alpha = c.copy(); }
            else if (o > alpha.objective() + EPS && o + EPS < beta.objective()) { delta = beta; beta = c.copy(); }
            else if (o > beta.objective() + EPS && o + EPS < delta.objective()) { delta = c.copy(); }
        }
    }

    // =====================================================================
    // BAT ALGORITHM  (mengikuti flowchart BA pada VDRPMDPC)
    // =====================================================================
    static class BA extends SearchBase {
        static final double FMIN = 0.0, FMAX = 2.0;      // rentang frekuensi
        static final double ALPHA = 0.9, GAMMA = 0.9;    // penurunan loudness, kenaikan pulse rate
        static final double R0 = 0.5, VMAX = 1.0;
        BA(int p, int it, int seed) { super(p, it, seed); }

        // Tahap BA:
        // 1. Inisialisasi populasi bat (posisi, kecepatan, frekuensi, loudness, pulse rate).
        // 2. Pemeriksaan constraint awal; jika tidak feasible -> perbaiki solusi.
        // 3. Evaluasi objective dan fitness tiap bat; tentukan bat terbaik x*.
        // 4. Tiap iterasi, tiap bat: update frekuensi -> update kecepatan -> update posisi
        //    -> local search (jika rand > pulse rate) -> periksa constraint -> perbaiki bila perlu
        //    -> evaluasi ulang -> terima solusi baru (fitness lebih baik DAN rand < loudness)
        //    -> update loudness dan pulse rate -> perbarui bat terbaik x*.
        // 5. Ulangi sampai iterasi maksimum.
        public Candidate optimize() {
            beginInit();
            Candidate[] bats = new Candidate[population];
            double[] v = new double[population], loud = new double[population], pulse = new double[population];
            Candidate best = null;
            for (int i = 0; i < population; i++) {
                bats[i] = checkRepairEvaluate(randomCandidate(rng));   // tahap 1-3
                v[i] = 0.0; loud[i] = 1.0; pulse[i] = R0;
                if (best == null || bats[i].objective() < best.objective()) best = bats[i].copy();
            }
            initRepaired = (int) repairedSolutions;
            double sum = 0; initBest = Double.MAX_VALUE; initWorst = 0;
            for (Candidate b : bats) { sum += b.objective(); initBest = Math.min(initBest, b.objective()); initWorst = Math.max(initWorst, b.objective()); }
            initMean = sum / population;
            beginIterations();                                          // === waktu komputasi mulai ===
            for (int iter = 0; iter < iterations; iter++) {
                long repairBefore = repairedSolutions;
                double meanLoud = 0, meanPulse = 0; for (int i = 0; i < population; i++) { meanLoud += loud[i]; meanPulse += pulse[i]; }
                meanLoud /= population; meanPulse /= population;
                int accepted = 0, local = 0;
                for (int i = 0; i < population; i++) {
                    double f = FMIN + (FMAX - FMIN) * rng.nextDouble();                  // update frekuensi
                    v[i] = Math.min(VMAX, v[i] + distance(bats[i], best) * f);            // update kecepatan
                    int moves = Math.max(1, (int) Math.round(v[i] * N / 4.0));
                    Candidate x = moveTowardBest(bats[i], best, moves);                   // update posisi
                    if (rng.nextDouble() > pulse[i]) {                                    // local search (berdasarkan pulse rate)
                        x = perturb(best, 1 + (int) Math.round(meanLoud * 2.0));
                        local++;
                    }
                    checkRepairEvaluate(x);                                               // constraint -> perbaiki -> evaluasi ulang
                    if (rng.nextDouble() < loud[i] && x.objective() + EPS < bats[i].objective()) {   // penerimaan solusi baru
                        bats[i] = x; accepted++;
                        loud[i] *= ALPHA;                                                 // update loudness
                        pulse[i] = R0 * (1.0 - Math.exp(-GAMMA * (iter + 1)));            // update pulse rate
                    }
                    if (x.objective() + EPS < best.objective()) best = x.copy();          // perbarui bat terbaik x*
                }
                trace[iter] = best.objective();
                iterElapsed[iter] = (System.nanoTime() - tIter0) / 1e9;
                dMeanA[iter] = meanLoud; dMeanR[iter] = meanPulse; dAccept[iter] = accepted; dLocal[iter] = local;
                dRepair[iter] = (int) (repairedSolutions - repairBefore);
            }
            endIterations();                                            // === waktu komputasi selesai ===
            bestSolution = best;
            return best;
        }

        /** Posisi baru: tarik bat sebanyak 'moves' langkah ke arah bat terbaik (swap-sequence). */
        Candidate moveTowardBest(Candidate bat, Candidate best, int moves) {
            Candidate x = bat.copy();
            for (int m = 0; m < moves; m++) {
                int p = rng.nextInt(N);
                int city = best.order[p];
                int q = p;
                for (int k = 0; k < N; k++) if (x.order[k] == city) { q = k; break; }
                swap(x.order, p, q);
                int c = 1 + rng.nextInt(N);
                x.drone[c] = best.drone[c]; x.anchor[c] = best.anchor[c];
            }
            return x;
        }
    }

    // =====================================================================
    // MODE DETAIL: satu run demonstrasi, tahap demi tahap sesuai flowchart
    // =====================================================================
    static void runDetail() {
        int pop = 20, seed = 1;
        System.out.printf(LOCALE, "%nMODE DETAIL: populasi %d, iterasi %d, seed %d%n(waktu pada mode ini hanya ilustrasi)%n", pop, maxIterations, seed);
        GWO g = new GWO(pop, maxIterations, seed);
        Candidate gb = g.optimize();
        System.out.println("\n==================== GWO - TAHAP DEMI TAHAP ====================");
        System.out.println("Tahap 1-3 | Inisialisasi populasi wolf, constraint awal, evaluasi");
        System.out.printf(LOCALE, "          Solusi awal yang diperbaiki: %d dari %d%n", g.initRepaired, pop);
        System.out.printf(LOCALE, "          Objective awal (s): terbaik %.2f | terburuk %.2f%n", g.initBest, g.initWorst);
        System.out.printf(LOCALE, "          Objective awal (s): rata-rata %.2f%n", g.initMean);
        System.out.println("Tahap 4   | Urutkan solusi -> Alpha, Beta, Delta (3 terbaik),");
        System.out.println("          Omega (sisanya: " + (pop - 3) + " wolf)");
        System.out.println("Tahap 5-6 | Iterasi: koefisien -> jarak -> posisi baru -> mode");
        System.out.println("          -> constraint -> perbaiki -> evaluasi -> update leader");
        System.out.println("Iter |   a   | Eksplor | Eksploit | Perbaiki | Obj Alpha | Fitness");
        for (int i = 0; i < maxIterations; i++)
            System.out.printf(LOCALE, "%4d | %5.3f | %7d | %8d | %8d | %9.2f | %.10f%n",
                    i + 1, g.dCoef[i], g.dExplore[i], g.dExploit[i], g.dRepair[i], g.trace[i], 1.0 / g.trace[i]);
        printDetailResult("GWO", gb, g);

        BA b = new BA(pop, maxIterations, seed);
        Candidate bb = b.optimize();
        System.out.println("\n==================== BA - TAHAP DEMI TAHAP ====================");
        System.out.println("Tahap 1-3 | Inisialisasi bat (posisi, kecepatan, frekuensi,");
        System.out.println("          loudness, pulse rate), constraint awal, evaluasi");
        System.out.printf(LOCALE, "          Solusi awal yang diperbaiki: %d dari %d%n", b.initRepaired, pop);
        System.out.printf(LOCALE, "          Objective awal (s): terbaik %.2f | terburuk %.2f%n", b.initBest, b.initWorst);
        System.out.printf(LOCALE, "          Objective awal (s): rata-rata %.2f%n", b.initMean);
        System.out.println("Tahap 4-5 | Iterasi: frekuensi -> kecepatan -> posisi -> local search");
        System.out.println("          -> constraint -> perbaiki -> evaluasi -> terima");
        System.out.println("          -> loudness/pulse rate -> bat terbaik x*");
        System.out.println("Iter | Loud   | Pulse  | Local | Terima | Perbaiki | Obj x*    | Fitness");
        for (int i = 0; i < maxIterations; i++)
            System.out.printf(LOCALE, "%4d | %6.4f | %6.4f | %5d | %6d | %8d | %9.2f | %.10f%n",
                    i + 1, b.dMeanA[i], b.dMeanR[i], b.dLocal[i], b.dAccept[i], b.dRepair[i], b.trace[i], 1.0 / b.trace[i]);
        printDetailResult("BA", bb, b);

        System.out.println("\n==================== PERBANDINGAN 1 RUN ====================");
        System.out.printf(LOCALE, "%-34s %16s %16s%n", "Indikator", "GWO", "BA");
        System.out.printf(LOCALE, "%-34s %16.2f %16.2f%n", "Objective (detik)", gb.objective(), bb.objective());
        System.out.printf(LOCALE, "%-34s %16.10f %16.10f%n", "Fitness = 1/objective", 1.0 / gb.objective(), 1.0 / bb.objective());
        System.out.printf(LOCALE, "%-34s %16.4f %16.4f%n", "Waktu komputasi iterasi (s)", g.iterSeconds(), b.iterSeconds());
        System.out.printf(LOCALE, "%-34s %16.4f %16.4f%n", "Waktu inisialisasi (s, tidak dihitung)", g.initSeconds(), b.initSeconds());
        System.out.printf(LOCALE, "%-34s %16d %16d%n", "Jumlah evaluasi (NFE)", g.evaluations(), b.evaluations());
        System.out.printf(LOCALE, "%-34s %16.3f %16.3f%n", "Waktu per evaluasi (ms)", 1000 * g.iterSeconds() / g.evaluations(), 1000 * b.iterSeconds() / b.evaluations());
    }
    static void printDetailResult(String name, Candidate best, SearchBase s) {
        System.out.printf(LOCALE, "%nHASIL TERBAIK %s%n", name);
        System.out.printf(LOCALE, "Objective : %.2f detik (%.2f menit)%n", best.objective(), best.objective() / 60.0);
        System.out.printf(LOCALE, "Fitness   : %.10f%n", 1.0 / best.objective());
        printWrapped(System.out, "Rute van  : ", best.evaluation.vanRoute);
        if (best.evaluation.sorties.isEmpty()) System.out.println("Drone     : tidak digunakan");
        else for (Sortie so : best.evaluation.sorties)
            System.out.printf(LOCALE, "Drone     : %-14s | %7.2f s (maks %.0f s)%n", so, so.duration, battery);
        System.out.printf(LOCALE, "Waktu komputasi (dari iterasi): %.4f s%n", s.iterSeconds());
        System.out.printf(LOCALE, "Waktu inisialisasi (tidak dihitung): %.4f s | NFE: %d%n", s.initSeconds(), s.evaluations());
    }

    // =====================================================================
    // LAPORAN
    // =====================================================================
    record RunRecord(String algorithm, int population, int seed, double objective,
                     double fitness, double seconds, double initSeconds, double cpuSeconds,
                     long evaluations, long repairs, Eval best) {}
    record Stats(String algorithm, int population, double meanObjective, double meanFitness,
                 double meanSeconds, double stdObjective, double meanEvaluations, double meanCpu, double meanInit) {}

    static List<Stats> aggregate(List<RunRecord> records) {
        ArrayList<Stats> result = new ArrayList<>();
        for (int pop : POPULATIONS) for (String alg : ALGORITHMS) {
            List<RunRecord> rs = new ArrayList<>();
            for (RunRecord r : records) if (r.population() == pop && r.algorithm().equals(alg)) rs.add(r);
            double so = 0, sf = 0, st = 0, se = 0, sc = 0, si = 0;
            for (RunRecord r : rs) { so += r.objective(); sf += r.fitness(); st += r.seconds(); se += r.evaluations(); sc += r.cpuSeconds(); si += r.initSeconds(); }
            double mo = so / rs.size(), var = 0;
            for (RunRecord r : rs) var += Math.pow(r.objective() - mo, 2);
            result.add(new Stats(alg, pop, mo, sf / rs.size(), st / rs.size(),
                    rs.size() > 1 ? Math.sqrt(var / (rs.size() - 1)) : 0, se / rs.size(), sc / rs.size(), si / rs.size()));
        }
        return result;
    }
    static Stats stat(List<Stats> all, String alg, int pop) {
        for (Stats s : all) if (s.algorithm().equals(alg) && s.population() == pop) return s;
        throw new IllegalStateException();
    }
    /** Semua hasil disimpan otomatis ke folder hasil_<jumlah pelanggan>, misalnya hasil_20. */
    static Path outputPath(String fileName) throws IOException {
        Path dir = Path.of("hasil_" + N);
        Files.createDirectories(dir);
        return dir.resolve(fileName);
    }

    static void writeRaw(List<RunRecord> records) throws IOException {
        ArrayList<String> lines = new ArrayList<>();
        lines.add("instans,algoritma,konfigurasi,populasi,run,status,objective_detik,fitness,waktu_komputasi_iterasi_detik,waktu_inisialisasi_detik,waktu_cpu_iterasi_detik,nfe,solusi_diperbaiki,jumlah_sortie");
        for (RunRecord r : records) {
            String config = r.population() == POPULATIONS[0] ? "A" : r.population() == POPULATIONS[1] ? "B" : "C";
            lines.add(String.format(LOCALE, "%s,%s,%s,%d,%d,FEASIBLE,%.8f,%.12f,%.8f,%.8f,%.8f,%d,%d,%d",
                    DATASET, r.algorithm(), config, r.population(), r.seed(), r.objective(), r.fitness(),
                    r.seconds(), r.initSeconds(), r.cpuSeconds(), r.evaluations(), r.repairs(), r.best().sorties.size()));
        }
        Files.write(outputPath("hasil_run" + outputSuffix + ".csv"), lines, StandardCharsets.UTF_8);
    }
    static void writeSummary(List<RunRecord> records) throws IOException {
        ArrayList<String> lines = new ArrayList<>();
        lines.add("instans,populasi,mean_objective_gwo_detik,mean_objective_ba_detik,mean_fitness_gwo,mean_fitness_ba,mean_komputasi_gwo_detik,mean_komputasi_ba_detik");
        List<Stats> stats = aggregate(records);
        for (int pop : POPULATIONS) {
            Stats a = stat(stats, "GWO", pop), b = stat(stats, "BA", pop);
            lines.add(String.format(LOCALE, "%s,%d,%.8f,%.8f,%.12f,%.12f,%.8f,%.8f",
                    DATASET, pop, a.meanObjective(), b.meanObjective(), a.meanFitness(), b.meanFitness(),
                    a.meanSeconds(), b.meanSeconds()));
        }
        Files.write(outputPath("rekap" + outputSuffix + ".csv"), lines, StandardCharsets.UTF_8);
    }
    static Stats[] bestConfigs(List<RunRecord> records) {
        Stats bestA = null, bestB = null;
        for (Stats s : aggregate(records)) {
            if (s.algorithm().equals("GWO")) { if (bestA == null || s.meanObjective() < bestA.meanObjective()) bestA = s; }
            else if (bestB == null || s.meanObjective() < bestB.meanObjective()) bestB = s;
        }
        return new Stats[]{bestA, bestB};
    }
    static String winnerOf(Stats a, Stats b) {
        return Math.abs(a.meanObjective() - b.meanObjective()) < 1e-8 ? "SETARA" : a.meanObjective() < b.meanObjective() ? "GWO" : "BA";
    }
    static void writeBestConfiguration(List<RunRecord> records) throws IOException {
        Stats[] b = bestConfigs(records);
        List<String> lines = List.of(
                "instans,populasi_terbaik_gwo,mean_objective_gwo_detik,populasi_terbaik_ba,mean_objective_ba_detik,algoritma_unggul",
                String.format(LOCALE, "%s,%d,%.8f,%d,%.8f,%s", DATASET, b[0].population(), b[0].meanObjective(),
                        b[1].population(), b[1].meanObjective(), winnerOf(b[0], b[1])));
        Files.write(outputPath("tabel2_terbaik" + outputSuffix + ".csv"), lines, StandardCharsets.UTF_8);
    }

    /** Tabel per run seperti pada skripsi: Run | Objective | Fitness | Waktu | Algoritma unggul. */
    static void printPerRunTables(List<RunRecord> records, PrintStream out) {
        for (int pop : POPULATIONS) {
            out.printf(LOCALE, "%n================ PENGUJIAN %s | POPULASI %d | %d RUN ================%n", DATASET, pop, runs);
            out.println("Run | Obj GWO (s) | Obj BA (s)  | Fitness GWO   | Fitness BA    | Waktu GWO(s) | Waktu BA(s) | Unggul");
            double so1 = 0, so2 = 0, sf1 = 0, sf2 = 0, st1 = 0, st2 = 0; int n = 0;
            for (int seed = 1; seed <= runs; seed++) {
                RunRecord g = null, b = null;
                for (RunRecord r : records) if (r.population() == pop && r.seed() == seed) { if (r.algorithm().equals("GWO")) g = r; else b = r; }
                String w = g.objective() < b.objective() - 1e-8 ? "GWO" : b.objective() < g.objective() - 1e-8 ? "BA" : "SERI";
                out.printf(LOCALE, "%3d | %11.2f | %11.2f | %.10f | %.10f | %12.4f | %11.4f | %s%n",
                        seed, g.objective(), b.objective(), g.fitness(), b.fitness(), g.seconds(), b.seconds(), w);
                so1 += g.objective(); so2 += b.objective(); sf1 += g.fitness(); sf2 += b.fitness(); st1 += g.seconds(); st2 += b.seconds(); n++;
            }
            out.printf(LOCALE, "Rata| %11.2f | %11.2f | %.10f | %.10f | %12.4f | %11.4f | %s%n",
                    so1 / n, so2 / n, sf1 / n, sf2 / n, st1 / n, st2 / n, so1 < so2 ? "GWO" : so2 < so1 ? "BA" : "SERI");
        }
    }
    static void printSummary(List<RunRecord> records, PrintStream out) {
        out.println("\n=========== TABEL 1: RATA-RATA " + runs + " RUN ===========");
        out.println("Obj = objective (detik), Waktu = komputasi dari iterasi (detik)");
        out.println("Pop | Obj GWO  | Obj BA   | Fitness GWO  | Fitness BA   | W GWO  | W BA");
        out.println("----+----------+----------+--------------+--------------+--------+--------");
        List<Stats> stats = aggregate(records);
        for (int pop : POPULATIONS) {
            Stats a = stat(stats, "GWO", pop), b = stat(stats, "BA", pop);
            out.printf(LOCALE, "%3d | %8.2f | %8.2f | %.10f | %.10f | %6.4f | %6.4f%n",
                    pop, a.meanObjective(), b.meanObjective(), a.meanFitness(), b.meanFitness(),
                    a.meanSeconds(), b.meanSeconds());
        }
        Stats[] best = bestConfigs(records);
        out.println("\n=========== TABEL 2: KONFIGURASI TERBAIK ===========");
        out.printf(LOCALE, "Dataset : %s%n", DATASET);
        out.printf(LOCALE, "GWO     : populasi %d | mean %.2f s%n", best[0].population(), best[0].meanObjective());
        out.printf(LOCALE, "BA      : populasi %d | mean %.2f s%n", best[1].population(), best[1].meanObjective());
        out.println("Algoritma unggul (mean objective terkecil): " + winnerOf(best[0], best[1]));
        out.println("Mean fitness = rata-rata 1/objective tiap run,");
        out.println("BUKAN 1/mean objective.");
    }
    static void printTimingTable(List<RunRecord> records, PrintStream out) {
        out.println("\n================ TABEL 3: VALIDASI WAKTU KOMPUTASI (rata-rata per run) ================");
        out.println("Waktu dihitung mulai iterasi berjalan; inisialisasi populasi dicatat terpisah.");
        out.println("Pop | NFE GWO | NFE BA | ms/eval GWO | ms/eval BA | CPU GWO(s) | CPU BA(s) | Init GWO(s) | Init BA(s)");
        List<Stats> stats = aggregate(records);
        for (int pop : POPULATIONS) {
            Stats a = stat(stats, "GWO", pop), b = stat(stats, "BA", pop);
            out.printf(LOCALE, "%3d | %7.0f | %6.0f | %11.4f | %10.4f | %10.4f | %9.4f | %11.5f | %9.5f%n", pop,
                    a.meanEvaluations(), b.meanEvaluations(), 1000 * a.meanSeconds() / a.meanEvaluations(),
                    1000 * b.meanSeconds() / b.meanEvaluations(), a.meanCpu(), b.meanCpu(), a.meanInit(), b.meanInit());
        }
        out.println("NFE sama = beban evaluasi sama; selisih waktu berasal dari operator algoritma dan biaya dekode solusi.");
    }
    /** Mencetak daftar rute dengan pembungkusan baris agar muat di terminal (maks 72 karakter). */
    static void printWrapped(PrintStream out, String label, List<Integer> route) {
        String indent = " ".repeat(label.length());
        StringBuilder line = new StringBuilder(label + "[");
        for (int i = 0; i < route.size(); i++) {
            String item = route.get(i) + (i < route.size() - 1 ? ", " : "]");
            if (line.length() + item.length() > 72) { out.println(line.toString().stripTrailing()); line = new StringBuilder(indent); }
            line.append(item);
        }
        out.println(line);
    }
    static void printBestRoutes(List<RunRecord> records, PrintStream out) {
        for (String alg : ALGORITHMS) {
            RunRecord best = null;
            for (RunRecord r : records) if (r.algorithm().equals(alg) && (best == null || r.objective() < best.objective())) best = r;
            out.printf(LOCALE, "%n=========== RUTE TERBAIK %s ===========%n", alg);
            out.printf(LOCALE, "Dari populasi %d | objective %.2f detik%n", best.population(), best.objective());
            printWrapped(out, "Van   : ", best.best().vanRoute);
            if (best.best().sorties.isEmpty()) out.println("Drone : tidak digunakan pada solusi terbaik ini");
            else {
                out.println("Drone (launch -> pelanggan -> rendezvous | durasi):");
                int k = 1;
                for (Sortie so : best.best().sorties)
                    out.printf(LOCALE, "  %2d. %-16s | %7.2f s%n", k++, so, so.duration);
            }
        }
    }
    static void printWinnerSummary(List<RunRecord> records, PrintStream out) {
        Stats[] b = bestConfigs(records);
        String winner = winnerOf(b[0], b[1]);
        out.println("\n================ KESIMPULAN SINGKAT ================");
        out.println("Algoritma | Mean objective terbaik (detik) | Hasil");
        out.printf(LOCALE, "GWO       | %29.2f | %s%n", b[0].meanObjective(), winner.equals("GWO") ? "TERBAIK" : "");
        out.printf(LOCALE, "BA        | %29.2f | %s%n", b[1].meanObjective(), winner.equals("BA") ? "TERBAIK" : "");
        out.println("Kesimpulan: " + winner);
    }
}