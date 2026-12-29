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
 * BFTeluguTranslator (V20) - Full On-Device Telugu (Google ML Kit te->en)
 * + Comprehensive Instant Offline Telugu Suffix/Grammar & Tenglish -> Blender English Engine.
 */
public final class BFTeluguTranslator {
    private static final String TAG = "BFTeluguTrans";

    public interface Callback {
        void onTranslated(String englishCmd, boolean wasTranslated);
    }

    private static final Pattern TELUGU_SCRIPT_PAT = Pattern.compile("[\\u0C00-\\u0C7F]");
    private static final Pattern TENGLISH_HINT_PAT = Pattern.compile(
        "\\b(?:cheyi|chey|cheyyi|cheyandi|pettu|pettandi|veyyi|vey|veyandi|metlu|rayi|chekka|"
        + "neeru|neellu|ituka|gaddi|bangaram|vendi|gaju|paina|kinda|nela|peddadi|chinnadi|"
        + "sannaga|lavuga|etthu|podavu|vedalpu|penchu|tagginchu|tirugu|tippu|jarupu|tiseyyi|"
        + "tolaginchu|kotta|kamanu|vongina|vangina|suryastamayam|vennela|ratiri|pagalu|merupu|"
        + "daani|dani|deenni|dinni|mottam|tarvata|mariyu|tho|meeda|paiki|kindaki|edama|kudi|"
        + "munduku|venakki|rangu)\\b",
        Pattern.CASE_INSENSITIVE
    );

    // Ordered multi-word phrases FIRST, then single words, then filler/suffix stripping
    private static final LinkedHashMap<String, String> TELUGU_MAP = new LinkedHashMap<>();
    private static final LinkedHashMap<String, String> TENGLISH_MAP = new LinkedHashMap<>();

    static {
        // --- Multi-word Telugu phrases ---
        TELUGU_MAP.put("వంగిన పైపు", "curved pipe");
        TELUGU_MAP.put("గోల్డెన్ అవర్", "golden hour");
        TELUGU_MAP.put("స్టూడియో లైట్స్", "studio lights");
        TELUGU_MAP.put("స్టూడియో లైట్", "studio lights");
        TELUGU_MAP.put("క్లియర్ సీన్", "clear scene");
        TELUGU_MAP.put("సీన్ క్లియర్", "clear scene");
        TELUGU_MAP.put("మొత్తం తీసేయి", "clear scene");
        TELUGU_MAP.put("మొత్తం డిలీట్", "clear scene");
        TELUGU_MAP.put("నేల మీద పెట్టు", "put on floor");
        TELUGU_MAP.put("నేల మీద", "put on floor");
        TELUGU_MAP.put("పైన పెట్టు", "snap on top");
        TELUGU_MAP.put("కింద పెట్టు", "snap under");
        TELUGU_MAP.put("మెత్తగా చేయి", "shade smooth");
        TELUGU_MAP.put("నునుపుగా చేయి", "shade smooth");
        TELUGU_MAP.put("ఫ్లాట్ చేయి", "shade flat");
        TELUGU_MAP.put("పెద్దది చేయి", "bigger");
        TELUGU_MAP.put("చిన్నది చేయి", "smaller");
        TELUGU_MAP.put("సన్నగా చేయి", "thinner");
        TELUGU_MAP.put("లావుగా చేయి", "thicker");
        TELUGU_MAP.put("ఎత్తు పెంచు", "taller");
        TELUGU_MAP.put("ఎత్తు తగ్గించు", "shorter");
        TELUGU_MAP.put("సిలిండర్ తో కట్", "cut with cylinder");
        TELUGU_MAP.put("క్యూబ్ తో కట్", "cut with cube");
        TELUGU_MAP.put("గోళం తో కట్", "cut with sphere");
        TELUGU_MAP.put("ఎడిట్ మోడ్", "edit mode");
        TELUGU_MAP.put("ఆబ్జెక్ట్ మోడ్", "object mode");
        TELUGU_MAP.put("టాప్ వ్యూ", "top view");
        TELUGU_MAP.put("ఫ్రంట్ వ్యూ", "front view");
        TELUGU_MAP.put("సైడ్ వ్యూ", "side view");
        TELUGU_MAP.put("కెమెరా వ్యూ", "camera view");
        TELUGU_MAP.put("జూమ్ ఇన్", "zoom in");
        TELUGU_MAP.put("జూమ్ అవుట్", "zoom out");
        TELUGU_MAP.put("యాడ్ చేయి", "add");
        TELUGU_MAP.put("యాడ్ చేయండి", "add");
        TELUGU_MAP.put("యాడ్ చెయ్", "add");
        TELUGU_MAP.put("డిలీట్ చేయి", "delete");
        TELUGU_MAP.put("డిలీట్ చేయండి", "delete");
        TELUGU_MAP.put("డిలీట్ చెయ్", "delete");
        TELUGU_MAP.put("డూప్లికేట్ చేయి", "duplicate");
        TELUGU_MAP.put("కాపీ చేయి", "duplicate");
        TELUGU_MAP.put("రొటేట్ చేయి", "rotate");
        TELUGU_MAP.put("స్కేల్ చేయి", "scale");
        TELUGU_MAP.put("మూవ్ చేయి", "move");
        TELUGU_MAP.put("బెవెల్ చేయి", "add bevel");
        TELUGU_MAP.put("సబ్డివైడ్ చేయి", "subdivide");
        TELUGU_MAP.put("ఎక్స్ట్రూడ్ చేయి", "extrude");

        // --- Objects & Primitives ---
        TELUGU_MAP.put("ఐకోస్పియర్", "icosphere");
        TELUGU_MAP.put("ఇకోస్పియర్", "icosphere");
        TELUGU_MAP.put("యూవీ స్పియర్", "uv sphere");
        TELUGU_MAP.put("క్యూబ్", "cube");
        TELUGU_MAP.put("ఘనం", "cube");
        TELUGU_MAP.put("బాక్స్", "cube");
        TELUGU_MAP.put("సిలిండర్", "cylinder");
        TELUGU_MAP.put("స్థూపం", "cylinder");
        TELUGU_MAP.put("గోళం", "sphere");
        TELUGU_MAP.put("స్పియర్", "sphere");
        TELUGU_MAP.put("కోన్", "cone");
        TELUGU_MAP.put("శంకువు", "cone");
        TELUGU_MAP.put("టోరస్", "torus");
        TELUGU_MAP.put("రింగ్", "torus");
        TELUGU_MAP.put("ప్లేన్", "plane");
        TELUGU_MAP.put("కోతి", "monkey");
        TELUGU_MAP.put("మంకీ", "monkey");
        TELUGU_MAP.put("మెట్లు", "stairs");
        TELUGU_MAP.put("ఆర్చ్", "arch");
        TELUGU_MAP.put("కమాను", "arch");
        TELUGU_MAP.put("పైపు", "pipe");
        TELUGU_MAP.put("పైప్", "pipe");
        TELUGU_MAP.put("కెమెరా", "camera");
        TELUGU_MAP.put("లైట్", "light");
        TELUGU_MAP.put("సూర్యుడు", "sun");

        // --- Materials, Colors & Lighting ---
        TELUGU_MAP.put("పాలరాయి", "marble");
        TELUGU_MAP.put("రాయి", "stone");
        TELUGU_MAP.put("రాతి", "stone");
        TELUGU_MAP.put("చెక్క", "wood");
        TELUGU_MAP.put("నీరు", "water");
        TELUGU_MAP.put("నీళ్లు", "water");
        TELUGU_MAP.put("ఇటుక", "brick");
        TELUGU_MAP.put("గడ్డి", "grass");
        TELUGU_MAP.put("బంగారం", "gold");
        TELUGU_MAP.put("బంగారు", "gold");
        TELUGU_MAP.put("వెండి", "silver");
        TELUGU_MAP.put("రాగి", "copper");
        TELUGU_MAP.put("గాజు", "glass");
        TELUGU_MAP.put("మెరుపు", "glow");
        TELUGU_MAP.put("గ్లో", "glow");
        TELUGU_MAP.put("సూర్యాస్తమయం", "sunset");
        TELUGU_MAP.put("పగలు", "daylight");
        TELUGU_MAP.put("రాత్రి", "night");
        TELUGU_MAP.put("వెన్నెల", "moonlight");
        TELUGU_MAP.put("ఎరుపు", "red");
        TELUGU_MAP.put("నీలం", "blue");
        TELUGU_MAP.put("ఆకుపచ్చ", "green");
        TELUGU_MAP.put("తెలుపు", "white");
        TELUGU_MAP.put("నలుపు", "black");
        TELUGU_MAP.put("పసుపు", "yellow");
        TELUGU_MAP.put("నారింజ", "orange");
        TELUGU_MAP.put("ఊదా", "purple");
        TELUGU_MAP.put("గులాబీ", "pink");

        // --- Actions, Directions & Dimensions ---
        TELUGU_MAP.put("బెవెల్", "bevel");
        TELUGU_MAP.put("ఎక్స్ట్రూడ్", "extrude");
        TELUGU_MAP.put("సబ్డివైడ్", "subdivide");
        TELUGU_MAP.put("బూలియన్", "boolean");
        TELUGU_MAP.put("కట్", "cut");
        TELUGU_MAP.put("జోడించు", "add");
        TELUGU_MAP.put("సృజించు", "add");
        TELUGU_MAP.put("యాడ్", "add");
        TELUGU_MAP.put("తొలగించు", "delete");
        TELUGU_MAP.put("తీసేయి", "delete");
        TELUGU_MAP.put("డిలీట్", "delete");
        TELUGU_MAP.put("జరుపు", "move");
        TELUGU_MAP.put("కదుపు", "move");
        TELUGU_MAP.put("మూవ్", "move");
        TELUGU_MAP.put("తిప్పు", "rotate");
        TELUGU_MAP.put("రొటేట్", "rotate");
        TELUGU_MAP.put("పెంచు", "scale");
        TELUGU_MAP.put("స్కేల్", "scale");
        TELUGU_MAP.put("అన్‌డూ", "undo");
        TELUGU_MAP.put("వెనక్కి వెళ్ళు", "undo");
        TELUGU_MAP.put("రీడూ", "redo");
        TELUGU_MAP.put("పైకి", "z");
        TELUGU_MAP.put("కిందకి", "z -");
        TELUGU_MAP.put("కుడికి", "x");
        TELUGU_MAP.put("ఎడమకు", "x -");
        TELUGU_MAP.put("ముందుకు", "y");
        TELUGU_MAP.put("వెనక్కి", "y -");
        TELUGU_MAP.put("ఎత్తు", "height");
        TELUGU_MAP.put("వెడల్పు", "width");
        TELUGU_MAP.put("పొడవు", "length");
        TELUGU_MAP.put("సైజ్", "size");
        TELUGU_MAP.put("రంగు", "color");
        TELUGU_MAP.put("మెటీరియల్", "material");
        TELUGU_MAP.put("తరువాత", "then");
        TELUGU_MAP.put("తర్వాత", "then");
        TELUGU_MAP.put("మరియు", "then");

        // --- Common Telugu filler/helper words stripped cleanly ---
        TELUGU_MAP.put("చేయండి", "");
        TELUGU_MAP.put("చేయి", "");
        TELUGU_MAP.put("చెయ్", "");
        TELUGU_MAP.put("పెట్టండి", "");
        TELUGU_MAP.put("పెట్టు", "");
        TELUGU_MAP.put("వేయండి", "");
        TELUGU_MAP.put("వేయి", "");
        TELUGU_MAP.put("ఇవ్వండి", "");
        TELUGU_MAP.put("ఇవ్వు", "");
        TELUGU_MAP.put("మార్చు", "");
        TELUGU_MAP.put("దీన్ని", "");
        TELUGU_MAP.put("దాన్ని", "");
        TELUGU_MAP.put("దీనికి", "");
        TELUGU_MAP.put("దానికి", "");
        TELUGU_MAP.put("ఇక్కడ", "");
        TELUGU_MAP.put("ఒక", "");
        TELUGU_MAP.put("కొత్త", "add");
        TELUGU_MAP.put("ని", "");
        TELUGU_MAP.put("ను", "");

        // --- Tenglish (Romanized Telugu) phrase & word mapping ---
        TENGLISH_MAP.put("mottam tiseyyi", "clear scene");
        TENGLISH_MAP.put("mottam delete cheyi", "clear scene");
        TENGLISH_MAP.put("nela meeda pettu", "put on floor");
        TENGLISH_MAP.put("floor meeda pettu", "put on floor");
        TENGLISH_MAP.put("paina pettu", "snap on top");
        TENGLISH_MAP.put("kinda pettu", "snap under");
        TENGLISH_MAP.put("vongina pipe", "curved pipe");
        TENGLISH_MAP.put("vangina pipe", "curved pipe");
        TENGLISH_MAP.put("cylinder tho cut cheyi", "cut with cylinder");
        TENGLISH_MAP.put("cube tho cut cheyi", "cut with cube");
        TENGLISH_MAP.put("sphere tho cut cheyi", "cut with sphere");
        TENGLISH_MAP.put("peddadi cheyi", "bigger");
        TENGLISH_MAP.put("chinnadi cheyi", "smaller");
        TENGLISH_MAP.put("sannaga cheyi", "thinner");
        TENGLISH_MAP.put("lavuga cheyi", "thicker");
        TENGLISH_MAP.put("etthu penchu", "taller");
        TENGLISH_MAP.put("etthu tagginchu", "shorter");
        TENGLISH_MAP.put("smooth cheyi", "shade smooth");
        TENGLISH_MAP.put("flat cheyi", "shade flat");
        TENGLISH_MAP.put("duplicate cheyi", "duplicate");
        TENGLISH_MAP.put("delete cheyi", "delete");
        TENGLISH_MAP.put("tiseyyi", "delete");
        TENGLISH_MAP.put("tolaginchu", "delete");
        TENGLISH_MAP.put("paiki jarupu", "move z");
        TENGLISH_MAP.put("kindaki jarupu", "move z -");
        TENGLISH_MAP.put("metlu", "stairs");
        TENGLISH_MAP.put("kamanu", "arch");
        TENGLISH_MAP.put("palarayi", "marble");
        TENGLISH_MAP.put("rayi", "stone");
        TENGLISH_MAP.put("raati", "stone");
        TENGLISH_MAP.put("chekka", "wood");
        TENGLISH_MAP.put("neeru", "water");
        TENGLISH_MAP.put("neellu", "water");
        TENGLISH_MAP.put("ituka", "brick");
        TENGLISH_MAP.put("gaddi", "grass");
        TENGLISH_MAP.put("bangaram", "gold");
        TENGLISH_MAP.put("bangaru", "gold");
        TENGLISH_MAP.put("vendi", "silver");
        TENGLISH_MAP.put("gaju", "glass");
        TENGLISH_MAP.put("merupu", "glow");
        TENGLISH_MAP.put("suryastamayam", "sunset");
        TENGLISH_MAP.put("vennela", "moonlight");
        TENGLISH_MAP.put("ratiri", "night");
        TENGLISH_MAP.put("pagalu", "daylight");
        TENGLISH_MAP.put("etthu", "height");
        TENGLISH_MAP.put("vedalpu", "width");
        TENGLISH_MAP.put("podavu", "length");
        TENGLISH_MAP.put("rangu", "color");
        TENGLISH_MAP.put("jarupu", "move");
        TENGLISH_MAP.put("tippu", "rotate");
        TENGLISH_MAP.put("tirugu", "rotate");
        TENGLISH_MAP.put("penchu", "scale");
        TENGLISH_MAP.put("tarvata", "then");
        TENGLISH_MAP.put("mariyu", "then");
        TENGLISH_MAP.put("kotta", "add");
        TENGLISH_MAP.put("add cheyi", "add");
        TENGLISH_MAP.put("add cheyyi", "add");
        TENGLISH_MAP.put("veyyi", "");
        TENGLISH_MAP.put("veyandi", "");
        TENGLISH_MAP.put("pettu", "");
        TENGLISH_MAP.put("pettandi", "");
        TENGLISH_MAP.put("cheyi", "");
        TENGLISH_MAP.put("cheyyi", "");
        TENGLISH_MAP.put("cheyandi", "");
        TENGLISH_MAP.put("chey", "");
        TENGLISH_MAP.put("deenni", "");
        TENGLISH_MAP.put("dinni", "");
        TENGLISH_MAP.put("daani", "");
        TENGLISH_MAP.put("dani", "");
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

        for (Map.Entry<String, String> e : TENGLISH_MAP.entrySet()) {
            String pat = "\\b" + Pattern.quote(e.getKey()) + "\\b";
            t = t.replaceAll(pat, e.getValue().isEmpty() ? " " : (" " + e.getValue() + " "));
        }
        t = t.replaceAll("-\\s+(\\d)", "-$1");
        t = t.replaceAll("\\s+", " ").trim();
        t = normalizeBlenderPhrase(t);
        return BFBlenderBridge.fixCommandTypos(t);
    }

    private static String offlineTeluguSync(String raw) {
        String t = raw == null ? "" : raw.trim();
        for (Map.Entry<String, String> e : TELUGU_MAP.entrySet()) {
            if (t.contains(e.getKey())) {
                t = t.replace(e.getKey(), e.getValue().isEmpty() ? " " : (" " + e.getValue() + " "));
            }
        }
        // Strip any remaining untranslated Telugu characters after dictionary pass
        t = t.replaceAll("[\\u0C00-\\u0C7F]+", " ");
        t = t.replaceAll("-\\s+(\\d)", "-$1");
        t = t.replaceAll("\\s+", " ").trim();
        t = normalizeBlenderPhrase(t);
        return BFBlenderBridge.fixCommandTypos(t);
    }

    private static String cleanTranslatedEnglish(String eng) {
        if (eng == null) return "";
        String t = eng.trim();
        t = t.replaceAll("(?i)\\b(?:please|can you|could you|just|do|the|a|an)\\b", " ");
        t = t.replaceAll("(?i)\\b(?:put|place|insert|create|make)\\s+(cube|sphere|icosphere|cylinder|cone|torus|plane|monkey|stairs|arch|pipe)\\b", "add $1");
        t = t.replaceAll("(?i)\\badd\\s+add\\b", "add");
        t = t.replaceAll("(?i)\\bapply\\s+material\\b", "material");
        t = t.replaceAll("(?i)\\bset\\s+color\\b", "color");
        t = t.replaceAll("[.,!?]+$", "").trim();
        t = t.replaceAll("\\s+", " ").trim();
        t = normalizeBlenderPhrase(t);
        return BFBlenderBridge.fixCommandTypos(t);
    }

    private static String normalizeBlenderPhrase(String s) {
        if (s == null || s.isEmpty()) return "";
        String[] segs = s.split("(?i)\\s+then\\s+");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i].trim();
            if (seg.isEmpty()) continue;
            String lowSeg = seg.toLowerCase(Locale.US);

            // Bare primitive name like "cube" or "sphere" -> "add cube"
            if (lowSeg.matches("^(?:cube|sphere|uv sphere|icosphere|cylinder|cone|torus|plane|monkey|arch|stairs|curved pipe)$")) {
                seg = "add " + lowSeg;
            } else {
                String[] toks = seg.split("\\s+");
                if (toks.length >= 2) {
                    String last = toks[toks.length - 1].toLowerCase(Locale.US);
                    if ("add".equals(last) || "delete".equals(last) || "move".equals(last)
                            || "rotate".equals(last) || "scale".equals(last) || "material".equals(last)
                            || "color".equals(last) || "glow".equals(last) || "cut".equals(last)) {
                        StringBuilder re = new StringBuilder(last);
                        for (int j = 0; j < toks.length - 1; j++) {
                            re.append(' ').append(toks[j]);
                        }
                        seg = re.toString();
                    }
                }
            }
            // Deduplicate accidental repeated leading verb ("add add cube" -> "add cube")
            seg = seg.replaceAll("(?i)^(add|delete|move|rotate|scale|color|material)\\s+\\1\\b", "$1");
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
            // 1. Instant offline domain pass first! If every Telugu token resolved cleanly, use it immediately (0ms latency!)
            final String instant = offlineTeluguSync(trimmed);
            if (!instant.isEmpty() && !containsTeluguScript(instant)) {
                cb.onTranslated(instant, true);
                return;
            }
            // 2. Otherwise use ML Kit On-Device te->en translator for open-ended Telugu sentences!
            if (teToEnTranslator != null && mlModelReady) {
                teToEnTranslator.translate(trimmed)
                    .addOnSuccessListener(translated -> {
                        String cleaned = cleanTranslatedEnglish(translated);
                        if (cleaned.isEmpty() || containsTeluguScript(cleaned)) {
                            cleaned = instant;
                        }
                        cb.onTranslated(cleaned, true);
                    })
                    .addOnFailureListener(e -> cb.onTranslated(instant, true));
                return;
            }
            cb.onTranslated(instant, true);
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
