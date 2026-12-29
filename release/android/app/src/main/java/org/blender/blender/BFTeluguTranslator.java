package org.blender.blender;

import android.util.Log;

import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * BFTeluguTranslator (V19) - Full On-Device Telugu (Google ML Kit te->en)
 * + Fast Tenglish (Romanized Telugu) -> Clean Blender English Command Engine.
 */
public final class BFTeluguTranslator {
    private static final String TAG = "BFTeluguTrans";

    public interface Callback {
        void onTranslated(String englishCmd, boolean wasTranslated);
    }

    private static final Pattern TELUGU_SCRIPT_PAT = Pattern.compile("[\\u0C00-\\u0C7F]");
    private static final Pattern TENGLISH_HINT_PAT = Pattern.compile(
        "\\b(?:cheyi|chey|cheyyi|pettu|pettandi|veyyi|vey|metlu|rayi|chekka|neeru|ituka|gaddi|"
        + "bangaram|vendi|gaju|paina|kinda|nela|peddadi|chinnadi|sannaga|lavuga|etthu|podavu|"
        + "vedalpu|penchu|tagginchu|tirugu|tippu|jarupu|tiseyyi|tolaginchu|kotta|kamanu|vongina|"
        + "suryastamayam|vennela|ratiri|pagalu|merupu|daani|mottam|tarvata|mariyu|tho|lo|meeda)\\b",
        Pattern.CASE_INSENSITIVE
    );

    // Ordered phrase-first maps (multi-word phrases before single words)
    private static final LinkedHashMap<String, String> TELUGU_DOMAIN_PRE = new LinkedHashMap<>();
    private static final LinkedHashMap<String, String> TENGLISH_PHRASES = new LinkedHashMap<>();

    static {
        // Telugu script domain phrases (protects Blender terms from literal mistranslation)
        TELUGU_DOMAIN_PRE.put("వంగిన పైపు", "curved pipe");
        TELUGU_DOMAIN_PRE.put("గోల్డెన్ అవర్", "golden hour");
        TELUGU_DOMAIN_PRE.put("స్టూడియో లైట్స్", "studio lights");
        TELUGU_DOMAIN_PRE.put("స్టూడియో లైట్", "studio lights");
        TELUGU_DOMAIN_PRE.put("క్లియర్ సీన్", "clear scene");
        TELUGU_DOMAIN_PRE.put("మొత్తం తీసేయి", "clear scene");
        TELUGU_DOMAIN_PRE.put("నేల మీద పెట్టు", "put on floor");
        TELUGU_DOMAIN_PRE.put("పైన పెట్టు", "snap on top");
        TELUGU_DOMAIN_PRE.put("కింద పెట్టు", "snap under");
        TELUGU_DOMAIN_PRE.put("మెత్తగా చేయి", "shade smooth");
        TELUGU_DOMAIN_PRE.put("క్యూబ్", "cube");
        TELUGU_DOMAIN_PRE.put("ఘనం", "cube");
        TELUGU_DOMAIN_PRE.put("సిలిండర్", "cylinder");
        TELUGU_DOMAIN_PRE.put("స్థూపం", "cylinder");
        TELUGU_DOMAIN_PRE.put("గోళం", "sphere");
        TELUGU_DOMAIN_PRE.put("స్పియర్", "sphere");
        TELUGU_DOMAIN_PRE.put("కోన్", "cone");
        TELUGU_DOMAIN_PRE.put("టోరస్", "torus");
        TELUGU_DOMAIN_PRE.put("ప్లేన్", "plane");
        TELUGU_DOMAIN_PRE.put("మెట్లు", "stairs");
        TELUGU_DOMAIN_PRE.put("ఆర్చ్", "arch");
        TELUGU_DOMAIN_PRE.put("కమాను", "arch");
        TELUGU_DOMAIN_PRE.put("పైపు", "pipe");
        TELUGU_DOMAIN_PRE.put("రాయి", "stone");
        TELUGU_DOMAIN_PRE.put("రాతి", "stone");
        TELUGU_DOMAIN_PRE.put("చెక్క", "wood");
        TELUGU_DOMAIN_PRE.put("నీరు", "water");
        TELUGU_DOMAIN_PRE.put("నీళ్లు", "water");
        TELUGU_DOMAIN_PRE.put("ఇటుక", "brick");
        TELUGU_DOMAIN_PRE.put("పాలరాయి", "marble");
        TELUGU_DOMAIN_PRE.put("గడ్డి", "grass");
        TELUGU_DOMAIN_PRE.put("బంగారం", "gold");
        TELUGU_DOMAIN_PRE.put("బంగారు", "gold");
        TELUGU_DOMAIN_PRE.put("వెండి", "silver");
        TELUGU_DOMAIN_PRE.put("గాజు", "glass");
        TELUGU_DOMAIN_PRE.put("మెరుపు", "glow");
        TELUGU_DOMAIN_PRE.put("సూర్యాస్తమయం", "sunset");
        TELUGU_DOMAIN_PRE.put("పగలు", "daylight");
        TELUGU_DOMAIN_PRE.put("రాత్రి", "night");
        TELUGU_DOMAIN_PRE.put("వెన్నెల", "moonlight");
        TELUGU_DOMAIN_PRE.put("బెవెల్", "bevel");
        TELUGU_DOMAIN_PRE.put("ఎక్స్ట్రూడ్", "extrude");
        TELUGU_DOMAIN_PRE.put("సబ్డివైడ్", "subdivide");
        TELUGU_DOMAIN_PRE.put("బూలియన్", "boolean");
        TELUGU_DOMAIN_PRE.put("కట్", "cut");
        TELUGU_DOMAIN_PRE.put("జోడించు", "add");
        TELUGU_DOMAIN_PRE.put("యాడ్ చేయి", "add");
        TELUGU_DOMAIN_PRE.put("తొలగించు", "delete");
        TELUGU_DOMAIN_PRE.put("తీసేయి", "delete");
        TELUGU_DOMAIN_PRE.put("జరుపు", "move");
        TELUGU_DOMAIN_PRE.put("తిప్పు", "rotate");
        TELUGU_DOMAIN_PRE.put("పెంచు", "scale");
        TELUGU_DOMAIN_PRE.put("ఎత్తు", "height");
        TELUGU_DOMAIN_PRE.put("వెడల్పు", "width");
        TELUGU_DOMAIN_PRE.put("పొడవు", "length");
        TELUGU_DOMAIN_PRE.put("తరువాత", "then");
        TELUGU_DOMAIN_PRE.put("మరియు", "then");
        TELUGU_DOMAIN_PRE.put("ఎరుపు", "red");
        TELUGU_DOMAIN_PRE.put("నీలం", "blue");
        TELUGU_DOMAIN_PRE.put("ఆకుపచ్చ", "green");
        TELUGU_DOMAIN_PRE.put("తెలుపు", "white");
        TELUGU_DOMAIN_PRE.put("నలుపు", "black");
        TELUGU_DOMAIN_PRE.put("పసుపు", "yellow");
        TELUGU_DOMAIN_PRE.put("నారింజ", "orange");

        // Tenglish (Romanized Telugu) phrase & word mapping
        TENGLISH_PHRASES.put("mottam tiseyyi", "clear scene");
        TENGLISH_PHRASES.put("mottam delete cheyi", "clear scene");
        TENGLISH_PHRASES.put("nela meeda pettu", "put on floor");
        TENGLISH_PHRASES.put("floor meeda pettu", "put on floor");
        TENGLISH_PHRASES.put("paina pettu", "snap on top");
        TENGLISH_PHRASES.put("kinda pettu", "snap under");
        TENGLISH_PHRASES.put("vongina pipe", "curved pipe");
        TENGLISH_PHRASES.put("vangina pipe", "curved pipe");
        TENGLISH_PHRASES.put("cylinder tho cut cheyi", "cut with cylinder");
        TENGLISH_PHRASES.put("cube tho cut cheyi", "cut with cube");
        TENGLISH_PHRASES.put("sphere tho cut cheyi", "cut with sphere");
        TENGLISH_PHRASES.put("peddadi cheyi", "bigger");
        TENGLISH_PHRASES.put("chinnadi cheyi", "smaller");
        TENGLISH_PHRASES.put("sannaga cheyi", "thinner");
        TENGLISH_PHRASES.put("lavuga cheyi", "thicker");
        TENGLISH_PHRASES.put("etthu penchu", "taller");
        TENGLISH_PHRASES.put("etthu tagginchu", "shorter");
        TENGLISH_PHRASES.put("smooth cheyi", "shade smooth");
        TENGLISH_PHRASES.put("flat cheyi", "shade flat");
        TENGLISH_PHRASES.put("duplicate cheyi", "duplicate");
        TENGLISH_PHRASES.put("delete cheyi", "delete");
        TENGLISH_PHRASES.put("tiseyyi", "delete");
        TENGLISH_PHRASES.put("tolaginchu", "delete");
        TENGLISH_PHRASES.put("metlu", "stairs");
        TENGLISH_PHRASES.put("kamanu", "arch");
        TENGLISH_PHRASES.put("rayi", "stone");
        TENGLISH_PHRASES.put("raati", "stone");
        TENGLISH_PHRASES.put("chekka", "wood");
        TENGLISH_PHRASES.put("neeru", "water");
        TENGLISH_PHRASES.put("neellu", "water");
        TENGLISH_PHRASES.put("ituka", "brick");
        TENGLISH_PHRASES.put("palarayi", "marble");
        TENGLISH_PHRASES.put("gaddi", "grass");
        TENGLISH_PHRASES.put("bangaram", "gold");
        TENGLISH_PHRASES.put("bangaru", "gold");
        TENGLISH_PHRASES.put("vendi", "silver");
        TENGLISH_PHRASES.put("gaju", "glass");
        TENGLISH_PHRASES.put("merupu", "glow");
        TENGLISH_PHRASES.put("suryastamayam", "sunset");
        TENGLISH_PHRASES.put("vennela", "moonlight");
        TENGLISH_PHRASES.put("ratiri", "night");
        TENGLISH_PHRASES.put("pagalu", "daylight");
        TENGLISH_PHRASES.put("etthu", "height");
        TENGLISH_PHRASES.put("vedalpu", "width");
        TENGLISH_PHRASES.put("podavu", "length");
        TENGLISH_PHRASES.put("jarupu", "move");
        TENGLISH_PHRASES.put("tippu", "rotate");
        TENGLISH_PHRASES.put("tirugu", "rotate");
        TENGLISH_PHRASES.put("penchu", "scale");
        TENGLISH_PHRASES.put("tarvata", "then");
        TENGLISH_PHRASES.put("mariyu", "then");
        TENGLISH_PHRASES.put("kotta", "add");
        TENGLISH_PHRASES.put("add cheyi", "add");
        TENGLISH_PHRASES.put("add cheyyi", "add");
        TENGLISH_PHRASES.put("veyyi", "");
        TENGLISH_PHRASES.put("pettu", "");
        TENGLISH_PHRASES.put("cheyi", "");
        TENGLISH_PHRASES.put("cheyyi", "");
        TENGLISH_PHRASES.put("chey", "");
        TENGLISH_PHRASES.put("daani", "");
        TENGLISH_PHRASES.put("dani", "");
    }

    private Translator teToEnTranslator;
    private volatile boolean mlModelReady = false;

    public BFTeluguTranslator() {
        initMlKitTranslator();
    }

    private void initMlKitTranslator() {
        try {
            TranslatorOptions opts = new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.TELUGU)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build();
            teToEnTranslator = Translation.getClient(opts);
            DownloadConditions conds = new DownloadConditions.Builder().build();
            teToEnTranslator.downloadModelIfNeeded(conds)
                .addOnSuccessListener(unused -> {
                    mlModelReady = true;
                    Log.i(TAG, "ML Kit Telugu->English model READY.");
                })
                .addOnFailureListener(e -> {
                    mlModelReady = false;
                    Log.w(TAG, "ML Kit Telugu model download deferred: " + e.getMessage());
                });
        } catch (Throwable t) {
            Log.w(TAG, "ML Kit translator init skipped", t);
        }
    }

    public boolean isMlModelReady() {
        return mlModelReady;
    }

    public static boolean containsTeluguScript(String text) {
        return text != null && TELUGU_SCRIPT_PAT.matcher(text).find();
    }

    public static boolean looksLikeTenglish(String text) {
        return text != null && TENGLISH_HINT_PAT.matcher(text).find();
    }

    public static String translateTenglishSync(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.US);
        if (t.isEmpty()) return "";

        for (Map.Entry<String, String> e : TENGLISH_PHRASES.entrySet()) {
            String pat = "\\b" + Pattern.quote(e.getKey()) + "\\b";
            t = t.replaceAll(pat, e.getValue().isEmpty() ? " " : (" " + e.getValue() + " "));
        }
        t = t.replaceAll("\\s+", " ").trim();
        t = reorderVerbFirst(t);
        return BFBlenderBridge.fixCommandTypos(t);
    }

    private static String fallbackTeluguSync(String raw) {
        String t = raw == null ? "" : raw.trim();
        for (Map.Entry<String, String> e : TELUGU_DOMAIN_PRE.entrySet()) {
            if (t.contains(e.getKey())) {
                t = t.replace(e.getKey(), " " + e.getValue() + " ");
            }
        }
        t = t.replaceAll("\\s+", " ").trim();
        t = reorderVerbFirst(t);
        return BFBlenderBridge.fixCommandTypos(t);
    }

    private static String cleanTranslatedEnglish(String eng) {
        if (eng == null) return "";
        String t = eng.trim();
        t = t.replaceAll("(?i)\\b(?:please|can you|could you|make a|create a|put a|add a|apply a)\\b", "add");
        t = t.replaceAll("(?i)\\badd\\s+add\\b", "add");
        t = t.replaceAll("(?i)\\bapply\\s+material\\b", "material");
        t = t.replaceAll("(?i)\\bset\\s+color\\b", "color");
        t = t.replaceAll("[.,!?]+$", "").trim();
        t = t.replaceAll("\\s+", " ").trim();
        t = reorderVerbFirst(t);
        return BFBlenderBridge.fixCommandTypos(t);
    }

    private static String reorderVerbFirst(String s) {
        if (s == null || s.isEmpty()) return "";
        String[] segs = s.split("(?i)\\s+then\\s+");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i].trim();
            if (seg.isEmpty()) continue;
            String[] toks = seg.split("\\s+");
            if (toks.length >= 2) {
                String last = toks[toks.length - 1].toLowerCase(Locale.US);
                if ("add".equals(last) || "delete".equals(last) || "move".equals(last)
                        || "rotate".equals(last) || "scale".equals(last) || "material".equals(last)
                        || "color".equals(last) || "glow".equals(last)) {
                    StringBuilder re = new StringBuilder(last);
                    for (int j = 0; j < toks.length - 1; j++) {
                        re.append(' ').append(toks[j]);
                    }
                    seg = re.toString();
                }
            }
            if (out.length() > 0) out.append(" then ");
            out.append(seg);
        }
        return out.toString();
    }

    public void translateToBlenderEnglish(final String raw, final Callback cb) {
        if (cb == null) return;
        if (raw == null || raw.trim().isEmpty()) {
            cb.onTranslated("", false);
            return;
        }
        final String trimmed = raw.trim();

        if (containsTeluguScript(trimmed)) {
            if (teToEnTranslator != null && mlModelReady) {
                teToEnTranslator.translate(trimmed)
                    .addOnSuccessListener(translated -> {
                        String cleaned = cleanTranslatedEnglish(translated);
                        if (cleaned.isEmpty() || containsTeluguScript(cleaned)) {
                            cleaned = fallbackTeluguSync(trimmed);
                        }
                        cb.onTranslated(cleaned, true);
                    })
                    .addOnFailureListener(e -> cb.onTranslated(fallbackTeluguSync(trimmed), true));
                return;
            }
            cb.onTranslated(fallbackTeluguSync(trimmed), true);
            return;
        }

        if (looksLikeTenglish(trimmed)) {
            cb.onTranslated(translateTenglishSync(trimmed), true);
            return;
        }

        cb.onTranslated(trimmed, false);
    }

    public void close() {
        if (teToEnTranslator != null) {
            try { teToEnTranslator.close(); } catch (Throwable ignored) {}
            teToEnTranslator = null;
        }
    }
}
