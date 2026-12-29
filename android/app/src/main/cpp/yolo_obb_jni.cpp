#include <jni.h>
#include <android/bitmap.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>

#include <ncnn/net.h>
#include <ncnn/cpu.h>
#include <ncnn/gpu.h>

// 預編譯 glslang 使用較新 libc++ 的 __hash_memory，NDK 28 的 libc++ 尚未提供；
// 提供 FNV-1a 版本以滿足連結（只用於 glslang 內部 hash table）。
namespace std {
inline namespace __ndk1 {
size_t __hash_memory(const void* ptr, size_t len) noexcept {
    const unsigned char* p = static_cast<const unsigned char*>(ptr);
    size_t h = 1469598103934665603ULL;
    for (size_t i = 0; i < len; ++i) {
        h ^= p[i];
        h *= 1099511628211ULL;
    }
    return h;
}
}
}

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#define LOG_TAG "OceanSeg"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

static ncnn::Net g_gate;
static ncnn::Net g_full;

static const int GATE_SIZE = 224;   // 純海分類器輸入尺寸 MobileNetV3-Small
static const int FULL_SIZE = 1280;  // OBB 完整推論輸入尺寸
static const int NUM_CLASSES = 5;
static const float GATE_OCEAN_THRESHOLD = 0.01f;  // 保留常數（實際門檻由 Java/Python 設定決定）

static const char* CLASS_NAMES[NUM_CLASSES] = {"fish", "boat", "bird", "net", "other"};
// OBB 類別門檻（預設 fish/boat/bird/other=0.5, net=0.35）
// 可透過 JNI nativeSetClassThresholds 由 App 設定頁動態更新
static const float DEFAULT_CLASS_THRESHOLDS[NUM_CLASSES] = {0.5f, 0.5f, 0.5f, 0.35f, 0.5f};
static float g_class_thresholds[NUM_CLASSES] = {0.5f, 0.5f, 0.5f, 0.35f, 0.5f};

struct Letterbox {
    float scale;
    int pad_x;
    int pad_y;
    int rw;
    int rh;
};

struct Box {
    int cls;
    float score;
    float x[4];
    float y[4];
    float ax1, ay1, ax2, ay2;
};

// 將模型輸出轉為 0~1 機率：若已是 sigmoid 輸出則直接回傳，否則視為 logit 再做 sigmoid
static inline float probability(float v) {
    // 模型通常已輸出 sigmoid 後的 0~1；若收到的是 logits 則再轉一次
    if (v >= 0.0f && v <= 1.0f) return v;
    return 1.0f / (1.0f + expf(-v));
}

// 依輸出的維度排列推算候選 anchor 數量（每個 anchor 有 4 框參數 + 5 類別 + 1 角度 = 10 通道）
static int anchor_count(const ncnn::Mat& out) {
    if (out.dims == 2) {
        if (out.h == 10) return out.w;
        if (out.w == 10) return out.h;
        return out.w;
    }
    if (out.dims == 3) {
        if (out.c == 10) return out.w * out.h;
        if (out.h == 10) return out.w;
        if (out.w == 10) return out.h;
    }
    return out.w * out.h;
}

// 從不同記憶體排列的模型輸出取出第 i 個 anchor、第 ch 個通道的值
static float out_get(const ncnn::Mat& out, int ch, int i) {
    // ch = 0..9（4 個框參數、5 個類別、1 個角度）
    if (out.dims == 2) {
        if (out.h == 10) return out.row(ch)[i];
        if (out.w == 10) return out.row(i)[ch];
    } else if (out.dims == 3) {
        if (out.c == 10) return out.channel(ch)[i];
        if (out.h == 10) return out.channel(0).row(ch)[i];
        if (out.w == 10) return out.channel(0).row(i)[ch];
    }
    return 0.0f;
}

// OBB 完整模型前處理：等比縮放並置中 padding 成 target×target，回傳 RGBA→RGB、0~1 正規化後的 ncnn::Mat
static ncnn::Mat preprocess(JNIEnv* env, jobject bitmap, int target, Letterbox& lb) {
    // 先檢查 Bitmap 格式與尺寸，取得像素記憶體位址
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return ncnn::Mat();
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return ncnn::Mat();
    }

    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != 0 || pixels == nullptr) {
        return ncnn::Mat();
    }

    int w = static_cast<int>(info.width);
    int h = static_cast<int>(info.height);
    const unsigned char* src = static_cast<const unsigned char*>(pixels);

    // 若 Bitmap 每列有對齊 padding，先複製成緊密排列的 RGBA 資料
    std::vector<unsigned char> tight;
    if (info.stride != static_cast<uint32_t>(w * 4)) {
        tight.resize(static_cast<size_t>(w) * h * 4);
        for (int y = 0; y < h; ++y) {
            memcpy(&tight[static_cast<size_t>(y) * w * 4],
                   src + static_cast<size_t>(y) * info.stride,
                   static_cast<size_t>(w) * 4);
        }
        src = tight.data();
    }

    // 計算 letterbox 縮放比例、縮放後寬高與置中 padding 偏移
    lb.scale = std::min(static_cast<float>(target) / w, static_cast<float>(target) / h);
    lb.rw = static_cast<int>(roundf(w * lb.scale));
    lb.rh = static_cast<int>(roundf(h * lb.scale));
    lb.pad_x = (target - lb.rw) / 2;
    lb.pad_y = (target - lb.rh) / 2;

    // 常見情況：解碼出來的圖已經長邊等於模型輸入（例如 1280×720），
    // 不需要 resize，直接逐列轉 RGBA→RGB float 並填進 letterbox 緩衝，省一次縮放與複製
    if (lb.rw == w && lb.rh == h) {
        ncnn::Mat in(target, target, 3);
        in.fill(114.0f / 255.0f);
        const float inv = 1.0f / 255.0f;
        #pragma omp parallel for schedule(static)
        for (int y = 0; y < h; ++y) {
            const unsigned char* srow = src + static_cast<size_t>(y) * w * 4;
            float* rrow = in.channel(0).row(lb.pad_y + y) + lb.pad_x;
            float* grow = in.channel(1).row(lb.pad_y + y) + lb.pad_x;
            float* brow = in.channel(2).row(lb.pad_y + y) + lb.pad_x;
            for (int x = 0; x < w; ++x) {
                rrow[x] = srow[4 * x] * inv;
                grow[x] = srow[4 * x + 1] * inv;
                brow[x] = srow[4 * x + 2] * inv;
            }
        }
        AndroidBitmap_unlockPixels(env, bitmap);
        return in;
    }

    // 一般情況：先縮放成 RGB 浮點影像，再轉為 0~1 正規化
    ncnn::Mat resized = ncnn::Mat::from_pixels_resize(
        src, ncnn::Mat::PIXEL_RGBA2RGB, w, h, lb.rw, lb.rh);
    AndroidBitmap_unlockPixels(env, bitmap);

    float norm[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
    resized.substract_mean_normalize(nullptr, norm);

    // 以灰色 114/255 填滿 letterbox，再把縮放後的圖片貼到置中位置
    ncnn::Mat in(target, target, 3);
    in.fill(114.0f / 255.0f);
    for (int c = 0; c < 3; ++c) {
        for (int y = 0; y < lb.rh; ++y) {
            float* dst = in.channel(c).row(lb.pad_y + y) + lb.pad_x;
            const float* src_row = resized.channel(c).row(y);
            memcpy(dst, src_row, static_cast<size_t>(lb.rw) * sizeof(float));
        }
    }
    return in;
}

// 純海分類器前處理：等比縮到 224×224 內、灰 114 padding、
// ImageNet mean/std 正規化（需與 PC 訓練時的 letterbox 前處理一致）
static ncnn::Mat preprocess_classifier(JNIEnv* env, jobject bitmap, int target) {
    // 檢查 Bitmap 格式與鎖定像素記憶體
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return ncnn::Mat();
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return ncnn::Mat();
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != 0 || pixels == nullptr) {
        return ncnn::Mat();
    }

    int w = static_cast<int>(info.width);
    int h = static_cast<int>(info.height);
    const unsigned char* src = static_cast<const unsigned char*>(pixels);

    // 若每列 stride 有額外 padding，複製為緊密排列的 RGBA 資料
    std::vector<unsigned char> tight;
    if (info.stride != static_cast<uint32_t>(w * 4)) {
        tight.resize(static_cast<size_t>(w) * h * 4);
        for (int y = 0; y < h; ++y) {
            memcpy(&tight[static_cast<size_t>(y) * w * 4],
                   src + static_cast<size_t>(y) * info.stride,
                   static_cast<size_t>(w) * 4);
        }
        src = tight.data();
    }

    // 計算等比縮放後的尺寸與置中 padding 位置
    float scale = std::min(static_cast<float>(target) / w, static_cast<float>(target) / h);
    int rw = static_cast<int>(roundf(w * scale));
    int rh = static_cast<int>(roundf(h * scale));
    int pad_x = (target - rw) / 2;
    int pad_y = (target - rh) / 2;

    // 先縮放成 RGB，再放到灰色 padding 的 letterbox 中央
    ncnn::Mat resized = ncnn::Mat::from_pixels_resize(
        src, ncnn::Mat::PIXEL_RGBA2RGB, w, h, rw, rh);
    AndroidBitmap_unlockPixels(env, bitmap);

    ncnn::Mat in(target, target, 3);
    in.fill(114.0f);
    for (int c = 0; c < 3; ++c) {
        for (int y = 0; y < rh; ++y) {
            float* dst = in.channel(c).row(pad_y + y) + pad_x;
            const float* src_row = resized.channel(c).row(y);
            memcpy(dst, src_row, static_cast<size_t>(rw) * sizeof(float));
        }
    }

    // ImageNet mean/std 正規化，與分類模型訓練設定一致
    const float mean_vals[3] = {0.485f * 255.f, 0.456f * 255.f, 0.406f * 255.f};
    const float norm_vals[3] = {
        1.0f / (0.229f * 255.f), 1.0f / (0.224f * 255.f), 1.0f / (0.225f * 255.f)};
    in.substract_mean_normalize(mean_vals, norm_vals);
    return in;
}

// 初始化 NCNN：設定 CPU/Vulkan 選項並載入純海分類器與 OBB 完整模型
extern "C" JNIEXPORT jboolean JNICALL
Java_com_ocean_segmentation_OceanDetector_nativeInit(
        JNIEnv* env, jclass clazz, jobject asset_manager) {
    AAssetManager* mgr = AAssetManager_fromJava(env, asset_manager);
    if (mgr == nullptr) return JNI_FALSE;

    // CPU 調校：優先使用大核、開啟硬體支援的 FP16 加速
    int cpu_count = ncnn::get_cpu_count();
    int big_count = ncnn::get_big_cpu_count();
    int max_threads = cpu_count > 0 ? std::min(cpu_count, 8) : 4;
    // 實測 S24 Ultra：4 條執行緒＋powersave 2 最快（8 條會變慢）
    int threads = std::min(max_threads, 4);
    int powersave = 0;
    if (ncnn::set_cpu_powersave(2) == 0) {
        powersave = 2;  // 只用大核
    }
    if (threads < 1) threads = 1;

    bool fp16 = ncnn::cpu_support_arm_asimdhp() || ncnn::cpu_support_x86_f16c();

    // 嘗試啟用 Vulkan GPU：分類器只有 ~2ms 留在 CPU，只有 OBB 完整模型放 GPU
    // 建立 GPU instance 並確認是否有可用的 Vulkan 裝置
    bool use_vulkan = false;
    int gpu_count = 0;
    int gpu_ret = ncnn::create_gpu_instance();
    if (gpu_ret == 0) {
        gpu_count = ncnn::get_gpu_count();
        use_vulkan = gpu_count > 0;
    }

    // 套用執行緒數、Vulkan 與 FP16 計算選項到兩個模型
    g_gate.opt.num_threads = threads;
    g_full.opt.num_threads = threads;
    g_gate.opt.use_vulkan_compute = false;
    g_full.opt.use_vulkan_compute = use_vulkan;
    if (use_vulkan) {
        g_full.set_vulkan_device(ncnn::get_default_gpu_index());
    }
    g_gate.opt.use_fp16_packed = fp16;
    g_full.opt.use_fp16_packed = fp16;
    g_gate.opt.use_fp16_storage = fp16;
    g_full.opt.use_fp16_storage = fp16;
    g_gate.opt.use_fp16_arithmetic = fp16;
    g_full.opt.use_fp16_arithmetic = fp16;

    LOGI("cpu=%d big=%d threads=%d powersave=%d fp16=%d vulkan=%d gpu_count=%d gpu_ret=%d",
         cpu_count, big_count, threads, powersave, fp16 ? 1 : 0,
         use_vulkan ? 1 : 0, gpu_count, gpu_ret);
    if (use_vulkan) {
        LOGI("vulkan gpu: %s", ncnn::get_gpu_info(ncnn::get_default_gpu_index()).device_name());
    }

    // 從 assets 載入分類器與 OBB 模型的 param/bin，任一載入失敗即初始化失敗
    int r1 = g_gate.load_param(mgr, "ocean_gate_224/model.ncnn.param");
    int r2 = g_gate.load_model(mgr, "ocean_gate_224/model.ncnn.bin");
    int r3 = g_full.load_param(mgr, "full_1280/model.ncnn.param");
    int r4 = g_full.load_model(mgr, "full_1280/model.ncnn.bin");
    LOGI("load gate(classifier) %d/%d full %d/%d", r1, r2, r3, r4);
    if (r1 != 0 || r2 != 0 || r3 != 0 || r4 != 0) return JNI_FALSE;

    // GPU 暖機已移除：啟動時不再先用 1280x1280 空白輸入跑一次推論，
    // 讓 App 開啟速度更快；第一次實際推論時才建立 Vulkan pipeline。
    return JNI_TRUE;
}

// 動態設定 OBB 五類別門檻（長度需為 5，數值需在 0~1；無效整組忽略）
extern "C" JNIEXPORT void JNICALL
Java_com_ocean_segmentation_OceanDetector_nativeSetClassThresholds(
        JNIEnv* env, jclass clazz, jfloatArray thresholds) {
    if (thresholds == nullptr) return;
    if (env->GetArrayLength(thresholds) != NUM_CLASSES) return;
    jfloat values[NUM_CLASSES];
    env->GetFloatArrayRegion(thresholds, 0, NUM_CLASSES, values);
    for (int i = 0; i < NUM_CLASSES; ++i) {
        float v = values[i];
        if (!(v >= 0.0f && v <= 1.0f)) return;
    }
    for (int i = 0; i < NUM_CLASSES; ++i) {
        g_class_thresholds[i] = values[i];
    }
    LOGI("class thresholds updated: %.3f %.3f %.3f %.3f %.3f",
         g_class_thresholds[0], g_class_thresholds[1], g_class_thresholds[2],
         g_class_thresholds[3], g_class_thresholds[4]);
}

// 純海分類器：回傳「有物件」的機率（0~1）；失敗回傳 -1
extern "C" JNIEXPORT jfloat JNICALL
Java_com_ocean_segmentation_OceanDetector_nativeGate(
        JNIEnv* env, jclass clazz, jobject bitmap) {
    // 前處理輸入圖片；失敗時回傳 -1 讓 Java 端走完整推論
    ncnn::Mat in = preprocess_classifier(env, bitmap, GATE_SIZE);
    if (in.empty()) return -1.0f;

    // 執行分類器取得單一 logit 輸出
    ncnn::Extractor ex = g_gate.create_extractor();
    ex.input("in0", in);
    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) return -1.0f;
    if (out.data == nullptr) return -1.0f;

    // 將 logit 經 sigmoid 轉成「有物件」機率
    float logit = static_cast<const float*>(out.data)[0];
    float prob = 1.0f / (1.0f + expf(-logit));
    return prob;
}

// 所有類別共用 NMS：重疊超過此值的同類別框只留最高分
static const float DEFAULT_NMS_IOU = 0.5f;

struct Pt {
    float x;
    float y;
};

// 以鞋帶公式計算多邊形面積
static float poly_area(const std::vector<Pt>& p) {
    float a = 0.0f;
    for (size_t i = 0; i < p.size(); ++i) {
        const Pt& c = p[i];
        const Pt& n = p[(i + 1) % p.size()];
        a += c.x * n.y - n.x * c.y;
    }
    return fabsf(a) * 0.5f;
}

// 把旋轉框四個頂點轉成逆時針順序的多邊形，供 IoU 裁切計算使用
static std::vector<Pt> box_poly(const Box& b) {
    std::vector<Pt> p(4);
    for (int i = 0; i < 4; ++i) {
        p[i] = {b.x[i], b.y[i]};
    }
    float signed_area = 0.0f;
    for (int i = 0; i < 4; ++i) {
        signed_area += p[i].x * p[(i + 1) % 4].y - p[(i + 1) % 4].x * p[i].y;
    }
    if (signed_area < 0.0f) {
        std::reverse(p.begin(), p.end());
    }
    return p;
}

// 判斷點 p 位於有向線段 a→b 的左側（正值）或右側（負值）
static inline float edge_side(const Pt& a, const Pt& b, const Pt& p) {
    return (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x);
}

// Sutherland-Hodgman：用 clip 凸多邊形的每條邊裁切 subject 凸多邊形
static std::vector<Pt> clip_polygon(std::vector<Pt> subject, const std::vector<Pt>& clip) {
    // 逐邊裁切：保留位於裁切邊內側與邊界交點的頂點
    for (size_t i = 0; i < clip.size() && !subject.empty(); ++i) {
        const Pt& a = clip[i];
        const Pt& b = clip[(i + 1) % clip.size()];
        std::vector<Pt> input = subject;
        subject.clear();
        for (size_t j = 0; j < input.size(); ++j) {
            const Pt& cur = input[j];
            const Pt& prev = input[(j + input.size() - 1) % input.size()];
            float d_cur = edge_side(a, b, cur);
            float d_prev = edge_side(a, b, prev);
            bool cur_in = d_cur >= 0.0f;
            bool prev_in = d_prev >= 0.0f;
            // 邊界穿越時計算交集點並插入多邊形
            if (cur_in != prev_in) {
                float denom = d_prev - d_cur;
                float t = fabsf(denom) > 1e-12f ? d_prev / denom : 0.0f;
                subject.push_back({prev.x + t * (cur.x - prev.x),
                                   prev.y + t * (cur.y - prev.y)});
            }
            if (cur_in) {
                subject.push_back(cur);
            }
        }
    }
    return subject;
}

// 旋轉框（四邊形）實際 IoU，避免軸對齊外框誤判重疊
static float polygon_iou(const Box& a, const Box& b) {
    // 先求兩多邊形面積，再以交集/聯集計算 IoU
    std::vector<Pt> pa = box_poly(a);
    std::vector<Pt> pb = box_poly(b);
    float area_a = poly_area(pa);
    float area_b = poly_area(pb);
    if (area_a <= 0.0f || area_b <= 0.0f) return 0.0f;

    std::vector<Pt> inter = clip_polygon(pa, pb);
    float inter_area = inter.size() >= 3 ? poly_area(inter) : 0.0f;
    float uni = area_a + area_b - inter_area;
    return uni > 0.0f ? inter_area / uni : 0.0f;
}

// OBB 完整偵測：前處理→NCNN 推論→解碼旋轉框→同類別多邊形 NMS→輸出 JSON 字串
extern "C" JNIEXPORT jstring JNICALL
Java_com_ocean_segmentation_OceanDetector_nativeDetect(
        JNIEnv* env, jclass clazz, jobject bitmap) {
    // 取得原圖寬高；失敗時回傳空結果與錯誤原因
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return env->NewStringUTF("{\"objects\":[],\"error\":\"bitmap\"}");
    }
    int orig_w = static_cast<int>(info.width);
    int orig_h = static_cast<int>(info.height);

    // 前處理成 1280×1280 letterbox 輸入
    Letterbox lb;
    ncnn::Mat in = preprocess(env, bitmap, FULL_SIZE, lb);
    if (in.empty()) {
        return env->NewStringUTF("{\"objects\":[],\"error\":\"preprocess\"}");
    }

    // 執行 OBB 模型推論並取得原始輸出張量
    ncnn::Extractor ex = g_full.create_extractor();
    ex.input("in0", in);
    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) {
        return env->NewStringUTF("{\"objects\":[],\"error\":\"extract\"}");
    }

    // 逐一解析每個 anchor：選出最高分類分數，低於門檻即略過
    int n = anchor_count(out);
    std::vector<Box> boxes;
    boxes.reserve(128);

    for (int i = 0; i < n; ++i) {
        int best_cls = 0;
        float best_score = 0.0f;
        for (int c = 0; c < NUM_CLASSES; ++c) {
            float v = probability(out_get(out, 4 + c, i));
            if (v > best_score) {
                best_score = v;
                best_cls = c;
            }
        }
        if (best_score < g_class_thresholds[best_cls]) continue;

        // 取出中心點、寬高與角度，換算旋轉框四個頂點（模型輸入座標）
        float cx = out_get(out, 0, i);
        float cy = out_get(out, 1, i);
        float w = out_get(out, 2, i);
        float h = out_get(out, 3, i);
        float angle = out_get(out, 9, i);

        float cosv = cosf(angle);
        float sinv = sinf(angle);
        float hw = w * 0.5f;
        float hh = h * 0.5f;
        float vx1 = hw * cosv;
        float vy1 = hw * sinv;
        float vx2 = -hh * sinv;
        float vy2 = hh * cosv;

        float px[4] = {cx + vx1 + vx2, cx - vx1 + vx2, cx - vx1 - vx2, cx + vx1 - vx2};
        float py[4] = {cy + vy1 + vy2, cy - vy1 + vy2, cy - vy1 - vy2, cy + vy1 - vy2};

        // 反向映射回原圖座標並限制在圖片範圍內，同時計算軸對齊外框
        Box b;
        b.cls = best_cls;
        b.score = best_score;
        for (int k = 0; k < 4; ++k) {
            float ox = (px[k] - lb.pad_x) / lb.scale;
            float oy = (py[k] - lb.pad_y) / lb.scale;
            b.x[k] = std::max(0.0f, std::min(ox, static_cast<float>(orig_w - 1)));
            b.y[k] = std::max(0.0f, std::min(oy, static_cast<float>(orig_h - 1)));
        }
        b.ax1 = *std::min_element(b.x, b.x + 4);
        b.ax2 = *std::max_element(b.x, b.x + 4);
        b.ay1 = *std::min_element(b.y, b.y + 4);
        b.ay2 = *std::max_element(b.y, b.y + 4);
        boxes.push_back(b);
    }

    // 依分數由高到低排序，再做同類別旋轉框 NMS（最多保留 100 個）
    std::sort(boxes.begin(), boxes.end(),
              [](const Box& a, const Box& b) { return a.score > b.score; });

    std::vector<Box> kept;
    for (const Box& b : boxes) {
        bool suppress = false;
        for (const Box& k : kept) {
            if (k.cls == b.cls && polygon_iou(b, k) > DEFAULT_NMS_IOU) {
                suppress = true;
                break;
            }
        }
        if (!suppress) {
            kept.push_back(b);
            if (kept.size() >= 100) break;
        }
    }

    // 將保留的偵測框序列化為 JSON 回傳給 Java 繪製與儲存
    std::string json = "{\"objects\":[";
    for (size_t i = 0; i < kept.size(); ++i) {
        const Box& b = kept[i];
        char buf[256];
        snprintf(buf, sizeof(buf),
                 "%s{\"class_id\":%d,\"name\":\"%s\",\"score\":%.4f,"
                 "\"polygon\":[[%.1f,%.1f],[%.1f,%.1f],[%.1f,%.1f],[%.1f,%.1f]]}",
                 i == 0 ? "" : ",", b.cls, CLASS_NAMES[b.cls], b.score,
                 b.x[0], b.y[0], b.x[1], b.y[1], b.x[2], b.y[2], b.x[3], b.y[3]);
        json += buf;
    }
    json += "]}";
    return env->NewStringUTF(json.c_str());
}
