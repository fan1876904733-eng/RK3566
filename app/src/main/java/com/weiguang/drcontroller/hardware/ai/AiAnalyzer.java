package com.weiguang.drcontroller.hardware.ai;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.weiguang.drcontroller.hardware.storage.CaseRepository;
import com.weiguang.drcontroller.hardware.storage.ImageRepository;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AI 多模态案例分析公共入口。
 *
 * 负责：把一次检测案例的影像（可见光/热成像/X-Ray，按实际存在顺序传入）与雷达数据
 * 整理成提示词，压缩图片为 base64 data URL，调用 DeepSeek 多模态模型（deepseek-flash）
 * 生成 Markdown 检测报告，并保存到历史记录。
 *
 * 供两处复用：
 * 1. AI分析页（AiFragment）手动分析历史案例；
 * 2. 小农助手"一键全检"：自动拍摄后立即分析并语音播报（可携带用户描述的目标 hint）。
 */
public final class AiAnalyzer {

    public interface Callback {
        void onSuccess(String report);
        void onError(String error);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AiAnalyzer() {
    }

    /**
     * 分析一个已保存的检测案例。
     *
     * @param context  上下文（建议传 application context）
     * @param record   案例记录（含影像引用与雷达快照）
     * @param userHint 用户对拍摄目标的口语描述，可为 null（如"我要拍一只白色的小兔子"）
     * @param callback 主线程回调：onSuccess(report) / onError(error)
     */
    public static void analyzeCase(
            Context context,
            CaseRepository.CaseRecord record,
            String userHint,
            Callback callback
    ) {
        if (context == null || record == null || callback == null) return;
        Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                List<DeepSeekClient.ImageInput> imageInputs = buildImageInputs(appContext, record);
                if (imageInputs.isEmpty()) {
                    MAIN.post(() -> callback.onError("案例中没有可读取的影像，请重新拍摄后再分析"));
                    return;
                }
                String systemPrompt = buildSystemPrompt();
                String userText = buildAnalysisPrompt(record, userHint);
                String radarWindow = CaseRepository.getRadarWindowSummary(appContext, record.getCaseId());
                if (!radarWindow.isEmpty()) userText += "\n" + radarWindow + "。样本不足时不得编造生命体征结论。";
                new DeepSeekClient().chatWithImages(
                        systemPrompt,
                        userText,
                        imageInputs,
                        new DeepSeekClient.Callback() {
                            @Override
                            public void onSuccess(String reply) {
                                try {
                                    CaseRepository.saveAiReport(appContext, record.getCaseId(), reply);
                                } catch (Throwable saveError) {
                                    callback.onError("分析已完成，但报告保存失败："
                                            + (saveError.getMessage() == null
                                            ? saveError.getClass().getSimpleName()
                                            : saveError.getMessage()));
                                    return;
                                }
                                callback.onSuccess(reply);
                            }

                            @Override
                            public void onError(String error) {
                                callback.onError(error);
                            }
                        }
                );
            } catch (Throwable t) {
                String error = t.getMessage() == null || t.getMessage().trim().isEmpty()
                        ? t.getClass().getSimpleName() : t.getMessage().trim();
                MAIN.post(() -> callback.onError(error));
            }
        });
    }

    private static String buildSystemPrompt() {
        return "根据案例实际提供的影像和雷达数据，生成简洁的 Markdown 检测分析报告。"
                + "只分析主要拍摄对象，按图前标签区分影像类型。\\n"
                + "# 检测分析报告\\n"
                + "## 检查信息\\n"
                + "列出时间、可辨认的检查对象和实际提供的检查方式。\\n"
                + "## 检查所见\\n"
                + "按实际提供的模态写可见所见，同一发现只描述一次。"
                + "有判读限制时简述，雷达有效读数仅列一次，缺失数据无需分项罗列。\\n"
                + "## 结论\\n"
                + "用一至两条概括主要发现或说明无法判断，不重述所见细节。"
                + "确有必要时附一条复测或专业复核建议。\\n"
                + "不要推测健康状态、诊断、严重程度或编造测量值、标准编号。"
                + "热图仅按实际证据描述相对温差，资料不足时明确写无法判断。"
                + "报告用于初步辅助判读，最终以专业复核为准。\\n"
                + "末尾单独一行以对象速览：开头，用一句简短口语描述拍摄主体和最重要的可见发现，供语音播报。";
    }

    private static String buildAnalysisPrompt(CaseRepository.CaseRecord record, String userHint) {
        StringBuilder sb = new StringBuilder();
        sb.append("以下是该设备一次检测案例的影像，请严格依据每张图前的设备类型标签区分可见光、热成像和X-Ray，不要根据图片顺序猜测类型。请先判断检测场景，再按对应场景逐一分析。\n");
        sb.append("案例拍摄时间：").append(formatTime(record.getTimeMillis())).append("\n");
        if (userHint != null && !userHint.trim().isEmpty()) {
            sb.append("用户对本次拍摄目标的描述（仅供参考，请以影像实际内容为准，两者冲突时以影像为准并指出差异）：").append(userHint.trim()).append("\n");
        }
        CaseRepository.RadarSnapshot radar = record.getRadarSnapshot();
        if (radar == null) {
            sb.append("毫米波雷达数据：暂无\n");
        } else {
            sb.append("毫米波雷达数据：\n");
            sb.append("  连接状态：").append(radar.isConnected() ? "连接成功" : "拍摄时待连接").append("\n");
            sb.append("  目标状态：").append(radar.getTargetStatus()).append("\n");
            sb.append("  距离：").append(radar.getDistance()).append("\n");
            sb.append("  呼吸：").append(radar.getBreathRate()).append("\n");
            sb.append("  心率：").append(radar.getHeartRate()).append("\n");
        }
        sb.append("\n请严格按专业检测报告模板输出上述内容，并记得在报告最后输出\"对象速览：\"一行。");
        return sb.toString();
    }

    /** 读取案例的可见光/热成像/X-Ray 图片，压缩为 base64 data URL 列表（可空）。 */
    private static List<DeepSeekClient.ImageInput> buildImageInputs(
            Context context,
            CaseRepository.CaseRecord record
    ) {
        List<DeepSeekClient.ImageInput> inputs = new ArrayList<>();
        addImageInput(inputs, context, record.getCameraImage(), "可见光实时图");
        addImageInput(inputs, context, record.getThermalImage(), "热成像图");
        addImageInput(inputs, context, record.getXrayImage(), "X-Ray影像图");
        return inputs;
    }

    private static void addImageInput(
            List<DeepSeekClient.ImageInput> inputs,
            Context context,
            ImageRepository.ImageRecord image,
            String label
    ) {
        if (image == null || image.getUri() == null) return;
        String dataUrl = compressToDataUrl(context, image.getUri(), 1024, 85);
        if (dataUrl != null) inputs.add(new DeepSeekClient.ImageInput(label, dataUrl));
    }

    /**
     * 从 MediaStore 读取图片 → 采样解码 → 限制最长边 → JPEG 压缩 → base64 data URL。
     * 任一步失败返回 null（调用方跳过该图），不抛出。
     */
    private static String compressToDataUrl(Context context, Uri uri, int maxEdge, int quality) {
        try {
            ContentResolver resolver = context.getContentResolver();

            // 先读尺寸，确定采样率，避免大图 OOM
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = resolver.openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            int width = bounds.outWidth;
            int height = bounds.outHeight;
            if (width <= 0 || height <= 0) return null;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            int sample = 1;
            while (width / (sample * 2) >= maxEdge
                    && height / (sample * 2) >= maxEdge) {
                sample *= 2;
            }
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;

            Bitmap bitmap;
            try (InputStream in = resolver.openInputStream(uri)) {
                if (in == null) return null;
                bitmap = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bitmap == null) return null;

            Bitmap finalBitmap = bitmap;
            int maxSide = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (maxSide > maxEdge) {
                float scale = (float) maxEdge / maxSide;
                int newWidth = Math.max(1, (int) (bitmap.getWidth() * scale));
                int newHeight = Math.max(1, (int) (bitmap.getHeight() * scale));
                finalBitmap = Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true);
                if (finalBitmap != bitmap) bitmap.recycle();
            }

            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                boolean ok = finalBitmap.compress(
                        Bitmap.CompressFormat.JPEG,
                        quality,
                        bos
                );
                if (!ok) return null;
                byte[] jpeg = bos.toByteArray();
                return "data:image/jpeg;base64,"
                        + Base64.encodeToString(jpeg, Base64.NO_WRAP);
            } finally {
                finalBitmap.recycle();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String formatTime(long timeMillis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                .format(new Date(timeMillis > 0L ? timeMillis : System.currentTimeMillis()));
    }
}
