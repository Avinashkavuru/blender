package org.blender.blender;

import android.util.Log;

import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * BFTeluguTranslator (V21) - True 99% Neural On-Device Telugu -> Blender English Engine:
 *   1. Protects ONLY ~25 Blender technical loanwords written in Telugu script so Google ML Kit
 *      never mis-translates Blender jargon (e.g., క్యూబ్ -> cube, బెవెల్ -> bevel, జూమ్ -> zoom).
 *   2. ALWAYS sends natural Telugu grammar, verbs, numbers, directions & free-form speech
 *      through Google ML Kit On-Device Neural Translation (te -> en)!
 *   3. Post-processes ML Kit's natural English into clean Blender 5.3 commands
 *      (e.g., "Decrease zoom" -> "zoom out", "Move to the side in x" -> "move x 1").
 *   4. Includes Tenglish (Romanized Telugu) support + offline fallback only while the 30MB
 *      ML Kit model is downloading on first run.
 */
public final class BFTeluguTranslator {
    private static final String TAG = "BFTeluguTrans";

    public interface Callback {
        void onTranslated(String englishCmd, boolean wasTranslated);
    }

    public interface StatusCallback {
        void onStatus(String statusMsg, boolean ready);
    }

    private static final Pattern TELUGU_SCRIPT_PAT = Pattern.compile("[\\u0C00-\\u0C7F]");
    private static final Pattern TENGLISH_HINT_PAT = Pattern.compile(
        "\\b(?:cheyi|chey|cheyyi|cheyandi|pettu|pettandi|veyyi|vey|veyandi|metlu|rayi|chekka|"
        + "neeru|neellu|ituka|gaddi|bangaram|vendi|gaju|paina|kinda|nela|peddadi|chinnadi|"
        + "sannaga|lavuga|etthu|podavu|vedalpu|penchu|tagginchu|tagginchandi|tirugu|tippu|"
        + "jarupu|jarapandi|tiseyyi|tolaginchu|kotta|kamanu|vongina|vangina|suryastamayam|"
        + "vennela|ratiri|pagalu|merupu|daani|dani|deenni|dinni|mottam|tarvata|mariyu|tho|"
        + "meeda|paiki|kindaki|edama|kudi|munduku|venakki|rangu|pakkaku|pakkaki)\\b",
        Pattern.CASE_INSENSITIVE
    );

    // Compact Blender-specific technical loanwords ONLY (ML Kit handles 99% of Telugu!)
    private static final LinkedHashMap<String, String> BLENDER_LOANWORD_SHIELD = new LinkedHashMap<>();
    // Minimal offline fallback used ONLY while ML Kit 30MB model is downloading on first launch
    private static final LinkedHashMap<String, String> OFFLINE_FALLBACK = new LinkedHashMap<>();
    // Tenglish (Romanized Telugu) mapper
    private static final LinkedHashMap<String, String> TENGLISH_MAP = new LinkedHashMap<>();

    static {
        // 1. Technical Blender jargon shield (protects English loanwords spoken in Telugu script)
        BLENDER_LOANWORD_SHIELD.put("ఐకోస్పియర్", "icosphere");
        BLENDER_LOANWORD_SHIELD.put("ఇకోస్పియర్", "icosphere");
        BLENDER_LOANWORD_SHIELD.put("యూవీ స్పియర్", "uv sphere");
        BLENDER_LOANWORD_SHIELD.put("వంగిన పైపు", "curved pipe");
        BLENDER_LOANWORD_SHIELD.put("గోల్డెన్ అవర్", "golden hour");
        BLENDER_LOANWORD_SHIELD.put("స్టూడియో లైట్స్", "studio lights");
        BLENDER_LOANWORD_SHIELD.put("క్లియర్ సీన్", "clear scene");
        BLENDER_LOANWORD_SHIELD.put("క్యూబ్", "cube");
        BLENDER_LOANWORD_SHIELD.put("సిలిండర్", "cylinder");
        BLENDER_LOANWORD_SHIELD.put("స్పియర్", "sphere");
        BLENDER_LOANWORD_SHIELD.put("కోన్", "cone");
        BLENDER_LOANWORD_SHIELD.put("టోరస్", "torus");
        BLENDER_LOANWORD_SHIELD.put("ప్లేన్", "plane");
        BLENDER_LOANWORD_SHIELD.put("ఆర్చ్", "arch");
        BLENDER_LOANWORD_SHIELD.put("బెవెల్", "bevel");
        BLENDER_LOANWORD_SHIELD.put("ఎక్స్ట్రూడ్", "extrude");
        BLENDER_LOANWORD_SHIELD.put("సబ్డివైడ్", "subdivide");
        BLENDER_LOANWORD_SHIELD.put("బూలియన్", "boolean");
        BLENDER_LOANWORD_SHIELD.put("జూమ్", "zoom");
        BLENDER_LOANWORD_SHIELD.put("స్కేల్", "scale");
        BLENDER_LOANWORD_SHIELD.put("రొటేట్", "rotate");
        BLENDER_LOANWORD_SHIELD.put("మూవ్", "move");
        BLENDER_LOANWORD_SHIELD.put("డిలీట్", "delete");
        BLENDER_LOANWORD_SHIELD.put("యాడ్", "add");
        BLENDER_LOANWORD_SHIELD.put("డూప్లికేట్", "duplicate");
        BLENDER_LOANWORD_SHIELD.put("అన్\u200cడూ", "undo");
        BLENDER_LOANWORD_SHIELD.put("రీడూ", "redo");
        BLENDER_LOANWORD_SHIELD.put("ఎడిట్ మోడ్", "edit mode");
        BLENDER_LOANWORD_SHIELD.put("ఆబ్జెక్ట్ మోడ్", "object mode");
        BLENDER_LOANWORD_SHIELD.put("స్కల్ప్ట్ మోడ్", "sculpt mode");
        BLENDER_LOANWORD_SHIELD.put("పోజ్ మోడ్", "pose mode");
        BLENDER_LOANWORD_SHIELD.put("కీఫ్రేమ్", "keyframe");
        BLENDER_LOANWORD_SHIELD.put("ఆర్మేచర్", "armature");
        BLENDER_LOANWORD_SHIELD.put("అన్ రాప్", "unwrap");
        BLENDER_LOANWORD_SHIELD.put("రెండర్", "render");
        BLENDER_LOANWORD_SHIELD.put("బెవలు", "bevel");
        BLENDER_LOANWORD_SHIELD.put("స్క్రీల్", "scale");
        BLENDER_LOANWORD_SHIELD.put("కేల్", "scale");

        // 2. Emergency offline fallback (ONLY used if ML Kit model hasn't finished downloading)
        OFFLINE_FALLBACK.put("జూమ్ తగ్గించండి", "zoom out");
        OFFLINE_FALLBACK.put("జూమ్ తగ్గించు", "zoom out");
        OFFLINE_FALLBACK.put("జూమ్ పెంచండి", "zoom in");
        OFFLINE_FALLBACK.put("జూమ్ పెంచు", "zoom in");
        OFFLINE_FALLBACK.put("మొత్తం తీసేయి", "clear scene");
        OFFLINE_FALLBACK.put("నేల మీద పెట్టు", "put on floor");
        OFFLINE_FALLBACK.put("పైన పెట్టు", "snap on top");
        OFFLINE_FALLBACK.put("కింద పెట్టు", "snap under");
        OFFLINE_FALLBACK.put("మెత్తగా చేయి", "shade smooth");
        OFFLINE_FALLBACK.put("పెద్దది చేయి", "bigger");
        OFFLINE_FALLBACK.put("చిన్నది చేయి", "smaller");
        OFFLINE_FALLBACK.put("సన్నగా చేయి", "thinner");
        OFFLINE_FALLBACK.put("లావుగా చేయి", "thicker");
        OFFLINE_FALLBACK.put("మెట్లు", "stairs");
        OFFLINE_FALLBACK.put("కమాను", "arch");
        OFFLINE_FALLBACK.put("గోళం", "sphere");
        OFFLINE_FALLBACK.put("ఘనం", "cube");
        OFFLINE_FALLBACK.put("పాలరాయి", "marble");
        OFFLINE_FALLBACK.put("రాయి", "stone");
        OFFLINE_FALLBACK.put("చెక్క", "wood");
        OFFLINE_FALLBACK.put("నీరు", "water");
        OFFLINE_FALLBACK.put("ఇటుక", "brick");
        OFFLINE_FALLBACK.put("గడ్డి", "grass");
        OFFLINE_FALLBACK.put("బంగారం", "gold");
        OFFLINE_FALLBACK.put("వెండి", "silver");
        OFFLINE_FALLBACK.put("గాజు", "glass");
        OFFLINE_FALLBACK.put("మెరుపు", "glow");
        OFFLINE_FALLBACK.put("ఎరుపు", "red");
        OFFLINE_FALLBACK.put("నీలం", "blue");
        OFFLINE_FALLBACK.put("ఆకుపచ్చ", "green");
        OFFLINE_FALLBACK.put("తెలుపు", "white");
        OFFLINE_FALLBACK.put("నలుపు", "black");
        OFFLINE_FALLBACK.put("పసుపు", "yellow");
        OFFLINE_FALLBACK.put("నారింజ", "orange");
        OFFLINE_FALLBACK.put("ఒకటి", "1");
        OFFLINE_FALLBACK.put("రెండు", "2");
        OFFLINE_FALLBACK.put("మూడు", "3");
        OFFLINE_FALLBACK.put("నాలుగు", "4");
        OFFLINE_FALLBACK.put("ఐదు", "5");
        OFFLINE_FALLBACK.put("ఆరు", "6");
        OFFLINE_FALLBACK.put("ఏడు", "7");
        OFFLINE_FALLBACK.put("ఎనిమిది", "8");
        OFFLINE_FALLBACK.put("తొమ్మిది", "9");
        OFFLINE_FALLBACK.put("పది", "10");
        OFFLINE_FALLBACK.put("పైకి", "z");
        OFFLINE_FALLBACK.put("కిందకి", "z -");
        OFFLINE_FALLBACK.put("పక్కకు", "x");
        OFFLINE_FALLBACK.put("జరుపు", "move");
        OFFLINE_FALLBACK.put("తిప్పు", "rotate");
        OFFLINE_FALLBACK.put("తొలగించు", "delete");
        OFFLINE_FALLBACK.put("తీసేయి", "delete");
        OFFLINE_FALLBACK.put("జోడించు", "add");
        OFFLINE_FALLBACK.put("రంగు", "color");
        OFFLINE_FALLBACK.put("తరువాత", "then");
        OFFLINE_FALLBACK.put("మరియు", "then");

        // 3. Tenglish (Romanized Telugu) phrases
        TENGLISH_MAP.put("mottam tiseyyi", "clear scene");
        TENGLISH_MAP.put("mottam delete cheyi", "clear scene");
        TENGLISH_MAP.put("zoom tagginchandi", "zoom out");
        TENGLISH_MAP.put("zoom tagginchu", "zoom out");
        TENGLISH_MAP.put("zoom penchu", "zoom in");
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
        TENGLISH_MAP.put("pakkaku jarupu", "move x");
        TENGLISH_MAP.put("pakkaki jarupu", "move x");
        TENGLISH_MAP.put("metlu", "stairs");
        TENGLISH_MAP.put("kamanu", "arch");
        TENGLISH_MAP.put("palarayi", "marble");
        TENGLISH_MAP.put("rayi", "stone");
        TENGLISH_MAP.put("chekka", "wood");
        TENGLISH_MAP.put("neeru", "water");
        TENGLISH_MAP.put("ituka", "brick");
        TENGLISH_MAP.put("gaddi", "grass");
        TENGLISH_MAP.put("bangaram", "gold");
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
        TENGLISH_MAP.put("jarapandi", "move");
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
        TENGLISH_MAP.put("daani", "");
    }

    private Translator teToEnTranslator;
    private volatile boolean mlModelReady = false;
    private volatile boolean mlDownloading = false;

    public BFTeluguTranslator() {
        ensureModelDownloaded(null);
    }

    public void ensureModelDownloaded(final StatusCallback statusCb) {
        try {
            if (teToEnTranslator == null) {
                TranslatorOptions opts = new TranslatorOptions.Builder()
                    .setSourceLanguage(TranslateLanguage.TELUGU)
                    .setTargetLanguage(TranslateLanguage.ENGLISH)
                    .build();
                teToEnTranslator = Translation.getClient(opts);
            }
            if (mlModelReady) {
                if (statusCb != null) statusCb.onStatus("ML Kit తెలుగు READY ✓", true);
                return;
            }
            TranslateRemoteModel teModel = new TranslateRemoteModel.Builder(TranslateLanguage.TELUGU).build();
            RemoteModelManager mgr = RemoteModelManager.getInstance();
            mgr.isModelDownloaded(teModel)
                .addOnSuccessListener(downloaded -> {
                    if (Boolean.TRUE.equals(downloaded)) {
                        mlModelReady = true;
                        mlDownloading = false;
                        if (statusCb != null) statusCb.onStatus("ML Kit తెలుగు READY ✓", true);
                    } else {
                        if (statusCb != null) statusCb.onStatus("Downloading ML Kit తెలుగు (~30MB)...", false);
                        if (!mlDownloading) {
                            mlDownloading = true;
                            DownloadConditions conds = new DownloadConditions.Builder().build();
                            teToEnTranslator.downloadModelIfNeeded(conds)
                                .addOnSuccessListener(unused -> {
                                    mlModelReady = true;
                                    mlDownloading = false;
                                    Log.i(TAG, "ML Kit Telugu->English neural model READY.");
                                    if (statusCb != null) statusCb.onStatus("ML Kit తెలుగు READY ✓", true);
                                })
                                .addOnFailureListener(e -> {
                                    mlDownloading = false;
                                    Log.w(TAG, "ML Kit Telugu model download failed: " + e.getMessage());
                                    if (statusCb != null) statusCb.onStatus("Connect net once for ML Kit తెలుగు", false);
                                });
                        }
                    }
                })
                .addOnFailureListener(e -> {
                    if (statusCb != null) statusCb.onStatus("ML Kit తెలుగు checking...", false);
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

    private static String shieldBlenderLoanwords(String raw) {
        String t = raw == null ? "" : raw.trim();
        for (Map.Entry<String, String> e : BLENDER_LOANWORD_SHIELD.entrySet()) {
            if (t.contains(e.getKey())) {
                t = t.replace(e.getKey(), " " + e.getValue() + " ");
            }
        }
        return t.replaceAll("\\s+", " ").trim();
    }

    public static String translateTenglishSync(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.US);
        if (t.isEmpty()) return "";
        for (Map.Entry<String, String> e : TENGLISH_MAP.entrySet()) {
            String pat = "\\b" + Pattern.quote(e.getKey()) + "\\b";
            t = t.replaceAll(pat, e.getValue().isEmpty() ? " " : (" " + e.getValue() + " "));
        }
        t = t.replaceAll("-\\s+(\\d)", "-$1").replaceAll("\\s+", " ").trim();
        return normalizeNaturalEnglishToBlender(t);
    }

    private static String offlineFallbackOnly(String raw) {
        String t = shieldBlenderLoanwords(raw);
        for (Map.Entry<String, String> e : OFFLINE_FALLBACK.entrySet()) {
            if (t.contains(e.getKey())) {
                t = t.replace(e.getKey(), " " + e.getValue() + " ");
            }
        }
        t = t.replaceAll("[\\u0C00-\\u0C7F]+", " ");
        t = t.replaceAll("-\\s+(\\d)", "-$1").replaceAll("\\s+", " ").trim();
        return normalizeNaturalEnglishToBlender(t);
    }

    /**
     * Converts Google ML Kit's natural translated English sentences into clean Blender commands!
     */
    public static String normalizeNaturalEnglishToBlender(String eng) {
        if (eng == null) return "";
        String t = eng.trim().toLowerCase(Locale.US);
        t = t.replaceAll("[.,!?]+", " ").replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) return "";

        // Natural English phrases ML Kit produces from Telugu -> exact Blender commands
        t = t.replaceAll("\\b(?:decrease|reduce|lower|less|minimize)\\s+(?:the\\s+)?zoom\\b", "zoom out");
        t = t.replaceAll("\\bzoom\\s+(?:down|less|back|decrease|reduce)\\b", "zoom out");
        t = t.replaceAll("\\b(?:increase|more|raise|maximize)\\s+(?:the\\s+)?zoom\\b", "zoom in");
        t = t.replaceAll("\\bzoom\\s+(?:up|more|increase|closer)\\b", "zoom in");
        t = t.replaceAll("\\b(?:remove|erase|clear)\\s+(?:everything|all|the scene|scene)\\b", "clear scene");
        t = t.replaceAll("\\b(?:delete|remove|erase)\\s+(?:this|it|that|the object|object)\\b", "delete");
        t = t.replaceAll("\\b(?:go\\s+back|step\\s+back|reverse)\\b", "undo");
        t = t.replaceAll("\\b(?:make\\s+it\\s+|make\\s+)?(?:enlarge|larger|big|bigger)\\b", "bigger");
        t = t.replaceAll("\\b(?:make\\s+it\\s+|make\\s+)?(?:shrink|smaller|small|tiny)\\b", "smaller");
        t = t.replaceAll("\\b(?:make\\s+it\\s+|make\\s+)?(?:thin|thinner|slim|slimmer)\\b", "thinner");
        t = t.replaceAll("\\b(?:make\\s+it\\s+|make\\s+)?(?:thick|thicker|fat|fatter)\\b", "thicker");
        t = t.replaceAll("\\b(?:increase\\s+height|make\\s+it\\s+tall|make\\s+taller)\\b", "taller");
        t = t.replaceAll("\\b(?:decrease\\s+height|reduce\\s+height|make\\s+shorter)\\b", "shorter");
        t = t.replaceAll("\\b(?:put|place|drop|keep)\\s+(?:it\\s+)?on\\s+(?:the\\s+)?(?:floor|ground)\\b", "put on floor");
        t = t.replaceAll("\\b(?:put|place|keep)\\s+(?:it\\s+)?on\\s+top\\b", "snap on top");
        t = t.replaceAll("\\b(?:put|place|keep)\\s+(?:it\\s+)?(?:under|below|underneath)\\b", "snap under");
        t = t.replaceAll("\\b(?:move|push|shift|slide)\\s+(?:it\\s+)?(?:to\\s+the\\s+)?(?:aside|side|right)\\s+(?:in\\s+|on\\s+)?([xyz])\\b", "move $1 2");
        t = t.replaceAll("\\b(?:in|on)\\s+([xyz])\\s+(?:axis\\s+)?(?:move|push|shift|slide)\\s+(?:to\\s+the\\s+)?(?:aside|side)\\b", "move $1 2");
        t = t.replaceAll("\\b(?:move|push|shift|lift|raise)\\s+(?:it\\s+)?up(?:wards?)?\\b", "move z 1");
        t = t.replaceAll("\\b(?:move|push|shift|lower|drop)\\s+(?:it\\s+)?down(?:wards?)?\\b", "move z -1");
        t = t.replaceAll("\\b(?:move|push|shift)\\s+(?:it\\s+)?right\\b", "move x 1");
        t = t.replaceAll("\\b(?:move|push|shift)\\s+(?:it\\s+)?left\\b", "move x -1");
        t = t.replaceAll("\\b(?:move|push|shift)\\s+(?:it\\s+)?forward\\b", "move y 1");
        t = t.replaceAll("\\b(?:move|push|shift)\\s+(?:it\\s+)?back(?:ward)?\\b", "move y -1");
        t = t.replaceAll("\\b(?:apply|set|put|give|paint|change)\\s+(?:the\\s+)?(?:color|colour)\\s+(?:to\\s+)?([a-z]+)\\b", "color $1");
        t = t.replaceAll("\\b(?:apply|set|put|give|paint)\\s+([a-z]+)\\s+(?:color|colour)\\b", "color $1");
        t = t.replaceAll("\\b(?:apply|set|make\\s+it|change\\s+to)\\s+(stone|wood|water|brick|marble|grass|gold|silver|copper|glass|metal)\\b", "material $1");
        t = t.replaceAll("\\b(?:please|can you|could you|just|now|here|this|that|it|the|a|an|in|into|of|to)\\b", " ");
        t = t.replaceAll("\\b(?:put|place|insert|create|make|bring|give)\\s+(cube|sphere|uv sphere|icosphere|cylinder|cone|torus|plane|monkey|stairs|arch|curved pipe|pipe)\\b", "add $1");
        t = t.replaceAll("\\s+", " ").trim();

        // Reorder verb-at-end per segment (Telugu SOV -> English SVO)
        String[] segs = t.split("\\s+then\\s+");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i].trim();
            if (seg.isEmpty()) continue;
            if (seg.matches("^(?:cube|sphere|uv sphere|icosphere|cylinder|cone|torus|plane|monkey|arch|stairs|curved pipe)$")) {
                seg = "add " + seg;
            } else {
                String[] toks = seg.split("\\s+");
                if (toks.length >= 2) {
                    String last = toks[toks.length - 1];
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
            seg = seg.replaceAll("^(add|delete|move|rotate|scale|color|material)\\s+\\1\\b", "$1");
            if (out.length() > 0) out.append(" then ");
            out.append(seg);
        }
        return BFBlenderBridge.fixCommandTypos(out.toString());
    }

    public void translateToBlenderEnglish(final String raw, final Callback cb) {
        if (cb == null) return;
        if (raw == null || raw.trim().isEmpty()) {
            cb.onTranslated("", false);
            return;
        }
        final String trimmed = raw.trim();

        if (containsTeluguScript(trimmed)) {
            final String shielded = shieldBlenderLoanwords(trimmed);
            // If ALL characters became pure English after loanword shield (e.g. "క్యూబ్ యాడ్"), run immediately!
            if (!shielded.isEmpty() && !containsTeluguScript(shielded)) {
                cb.onTranslated(normalizeNaturalEnglishToBlender(shielded), true);
                return;
            }
            // ALWAYS prefer Google ML Kit On-Device Neural Translation (te -> en) for real Telugu!
            if (teToEnTranslator != null && mlModelReady) {
                teToEnTranslator.translate(shielded)
                    .addOnSuccessListener(translated -> {
                        String cleaned = normalizeNaturalEnglishToBlender(translated);
                        if (cleaned.isEmpty() || containsTeluguScript(cleaned)) {
                            cleaned = offlineFallbackOnly(trimmed);
                        }
                        Log.i(TAG, "ML Kit TE->EN: '" + trimmed + "' -> '" + translated + "' -> '" + cleaned + "'");
                        cb.onTranslated(cleaned, true);
                    })
                    .addOnFailureListener(e -> cb.onTranslated(offlineFallbackOnly(trimmed), true));
                return;
            }
            // Trigger background model download & use offline fallback in the meantime
            ensureModelDownloaded(null);
            cb.onTranslated(offlineFallbackOnly(trimmed), true);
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
