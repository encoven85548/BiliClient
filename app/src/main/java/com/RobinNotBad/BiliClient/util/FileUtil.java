package com.RobinNotBad.BiliClient.util;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.util.Log;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.RobinNotBad.BiliClient.BiliTerminal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Objects;

//用于清除缓存，因为glide实际上会往本地存不少缩略图，时间一长就会爆炸
//清除调用我放在了每次刷新推荐页

public class FileUtil {
    public static void clearCache(Context context) {
        File cacheDir = context.getCacheDir();
        if (cacheDir.exists() && Objects.requireNonNull(cacheDir.listFiles()).length != 0)
            deleteFolder(cacheDir);
        Log.e("debug", "清除了缓存");
    }

    public static void deleteFolder(File folder) {
        if (folder == null || !folder.exists()) return;

        if (folder.isFile()) {
            folder.delete();
            return;
        }

        File[] templist = folder.listFiles();
        if (templist == null) return;

        for (File file : templist) {
            if (file.isFile()) {   //如果该项是文件，直接删除
                file.delete();
            } else {    //如果该项是目录
                // 直接递归：deleteFolder 自己会处理空目录。
                // 以前这里先用 listFiles 判断是否为空、为空就不进去，导致空文件夹永远不会被删掉，
                // 母文件夹也就删不干净；同时还多了一次 listFiles，低性能设备上删除成百上千个文件时很吃亏。
                deleteFolder(file);
            }
            // 以前每个文件都会打一条 Log.e，递归删除时打日志本身就非常耗时，改成仅在调试日志开启时输出
            if (Logu.LOGV_ENABLED) Log.v("debug", file.toString());
        }
        folder.delete();
    }

    public static String readString(File file) {
        if (file == null || !file.exists() || !file.canRead() || !file.isFile()) return null;
        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            FileInputStream inputStream = new FileInputStream(file);
            FileChannel channel = inputStream.getChannel();
            ByteBuffer buffer = ByteBuffer.allocate(1 << 13);
            int i;
            while ((i = channel.read(buffer)) != -1) {
                buffer.flip();
                outputStream.write(buffer.array(), 0, i);
                buffer.clear();
            }
            return outputStream.toString();
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    public static boolean checkStoragePermission() {
        int sdk = Build.VERSION.SDK_INT;
        if (sdk < 17) return true;
        Context context = BiliTerminal.context;
        return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    public static void requestStoragePermission(Activity activity) {
        ActivityCompat.requestPermissions(activity, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE}, 100);
    }

    /**
     * 「缓存路径」本身（不含 BiliClientDownload 子目录）：
     * 用户在实验室手动填的路径；没填就是系统的公共 Download 目录。
     */
    public static File getVideoDownloadBasePath() {
        String saved = SharedPreferencesUtil.getString("save_path_video", "");
        if (saved == null || saved.isEmpty())
            return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return new File(saved);
    }

    /**
     * 「缓存于 BiliClientDownload 文件夹内」打开时的实际缓存目录：
     * 在「缓存路径」下面再建一个 BiliClientDownload 子文件夹。
     * 默认就是 /storage/emulated/0/Download/BiliClientDownload
     */
    public static File getBiliClientDownloadDir() {
        return new File(getVideoDownloadBasePath(), "BiliClientDownload");
    }

    /**
     * 旧的缓存目录：以前视频是**直接**缓存在「缓存路径」里的（默认就是公共 Download 根目录）。
     * 迁移旧缓存、以及"旧目录里还有缓存没搬"的提示都用它。
     */
    public static File getLegacyVideoDownloadPath() {
        return getVideoDownloadBasePath();
    }

    /** 这个文件夹里是不是直接就有本应用的缓存媒体文件 */
    private static boolean hasCachedMedia(File dir) {
        return dir != null && dir.isDirectory()
                && (new File(dir, "video.mp4").exists() || new File(dir, "audio.m4a").exists());
    }

    /**
     * 这个文件夹看起来是不是本应用的缓存视频目录。
     * 单集（video.mp4 直接在文件夹里）和多集（子文件夹里才是 video.mp4）都算。
     */
    public static boolean isVideoCacheFolder(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        if (hasCachedMedia(dir)) return true;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory() && hasCachedMedia(child)) return true;
            }
        }
        return false;
    }

    /** 数一下某个目录里有多少个"本应用的缓存视频"文件夹（迁移前的询问、缓存页的提示用） */
    public static int countVideoCacheFolders(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] children = dir.listFiles();
        if (children == null) return 0;
        int count = 0;
        for (File child : children) {
            if (child.isDirectory() && !child.getName().startsWith(".") && isVideoCacheFolder(child)) count++;
        }
        return count;
    }

    /**
     * 把旧缓存目录里的缓存视频文件夹迁移到新目录。
     * <p>
     * 只搬"看起来是本应用缓存视频"的文件夹（含 video.mp4 / audio.m4a），
     * 公共 Download 目录里别的软件的文件一律不碰；重名的直接跳过、不覆盖；
     * 下载中（.DOWNLOADING 标记）的先不动。
     *
     * @return int[]{成功数, 失败/跳过数}
     */
    public static int[] migrateVideoCache(File from, File to) {
        int moved = 0, failed = 0;
        try {
            if (from == null || to == null || !from.isDirectory()) return new int[]{0, 0};
            String fromPath = from.getCanonicalPath();
            String toPath = to.getCanonicalPath();
            if (fromPath.equals(toPath)) return new int[]{0, 0};
            File[] children = from.listFiles();
            if (children == null) return new int[]{0, 0};
            if (!to.exists() && !to.mkdirs()) return new int[]{0, children.length};

            for (File child : children) {
                if (!child.isDirectory() || child.getName().startsWith(".")) continue;
                if (!isVideoCacheFolder(child)) continue;
                if (new File(child, ".DOWNLOADING").exists()) {
                    failed++;
                    continue;
                }
                File target = new File(to, child.getName());
                if (target.exists()) {
                    failed++;
                    continue;
                }
                if (child.renameTo(target)) moved++;
                else failed++;
            }
        } catch (Exception e) {
            e.printStackTrace();
            failed++;
        }
        return new int[]{moved, failed};
    }

    public static File getVideoDownloadPath() {
        // 「缓存路径」是基底目录；开关开着就在它下面再建一个 BiliClientDownload 子文件夹
        File base = getVideoDownloadBasePath();
        File path = SharedPreferencesUtil.getBoolean("save_in_biliclient_dir", true)
                ? new File(base, "BiliClientDownload")
                : base;

        try {
            File nomedia = new File(path, ".nomedia");
            // 【重要】这里原来的写法是：
            //     if (save_ban_gallery && !nomedia.exists()) nomedia.createNewFile();
            //     else if (nomedia.exists()) nomedia.delete();
            // 开关打开（默认就是打开）时，第二次调用会因为 !exists() 为假而落到 else 分支，
            // 把刚建好的 .nomedia 又删掉；第三次再建、第四次再删……
            // 也就是每调用一次就在外部存储上真写/真删一个文件，严格一次create一次delete来回抖。
            // 而 getVideoDownloadPath() 会在"点缓存按钮、打开缓存列表、删除缓存视频"时被调用，
            // 于是表现出来正好就是"一次流畅一次卡顿"（createNewFile 还可能触发媒体库重扫，特别慢）。
            // 正确逻辑：开关开着就保证文件存在，关着就保证文件不存在，状态对了就什么都不做。
            boolean banGallery = SharedPreferencesUtil.getBoolean("save_ban_gallery", true);
            if (banGallery) {
                if (!nomedia.exists()) nomedia.createNewFile();
            } else if (nomedia.exists()) {
                nomedia.delete();
            }
        } catch (Exception ignored) {
        }
        return path;
    }

    public static File getVideoDownloadPath(String title, String child) {
        File parentFolder = new File(getVideoDownloadPath(), stringToFile(title));
        if (child == null || child.isEmpty()) return parentFolder;
        return new File(parentFolder, stringToFile(child));
    }

    public static File getPicturePath() {
        String saved = SharedPreferencesUtil.getString("save_path_pictures", "");
        // 未设置或为空时，默认使用 /storage/emulated/0/Pictures
        if (saved == null || saved.isEmpty()) {
            saved = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES).toString();
        }
        return new File(saved);
    }

    public static File getDownloadPath() {
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
    }

    public static void requireTFCardPermission() {

    }

    public static String stringToFile(String str) {
        return str.substring(0, Math.min(85, str.length()))    //防止长度溢出
                .replace("|", "｜")
                .replace(":", "：")
                .replace("*", "﹡")
                .replace("?", "？")
                .replace("\"", "”")
                .replace("<", "＜")
                .replace(">", "＞")
                .replace("/", "／")
                .replace("\\", "＼");    //文件名里不能包含非法字符
    }

    public static String getFileNameFromLink(String link) {
        int length = link.length();
        for (int i = length - 1; i > 0; i--) {
            if (link.charAt(i) == '/') {
                return link.substring(i + 1);
            }
        }
        return "fail";
    }

    /**
     * 获取 /Documents/BiliClient 目录，不存在则创建
     */
    public static File getBiliClientDir() {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "BiliClient");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /**
     * 获取测试版登录信息文件：/Documents/BiliClient/LoginData.txt
     * 仅测试版(betaVer>0)使用，用于在更新版本后保留登录状态。
     */
    public static File getLoginDataFile() {
        return new File(getBiliClientDir(), "LoginData.txt");
    }

    /** 获取设置备份文件：/Documents/BiliClient/setting.txt */
    public static File getSettingFile() {
        return new File(getBiliClientDir(), "setting.txt");
    }

    /** 获取教程进度备份文件：/Documents/BiliClient/guide.txt */
    public static File getGuideFile() {
        return new File(getBiliClientDir(), "guide.txt");
    }

    /** 获取搜索历史备份文件：/Documents/BiliClient/SearchRecords.txt */
    public static File getSearchRecordsFile() {
        return new File(getBiliClientDir(), "SearchRecords.txt");
    }

    /** 获取登录信息文件：/Documents/BiliClient/login.txt（即使未登录也会创建） */
    public static File getLoginFile() {
        File file = new File(getBiliClientDir(), "login.txt");
        if (!file.exists()) {
            try {
                file.createNewFile();
            } catch (Exception ignored) {
            }
        }
        return file;
    }

    /** 保存登录信息(JSON字符串)到 login.txt，返回是否成功。空内容一律拒写，避免覆盖原有的有效备份 */
    public static boolean saveLoginFile(String json) {
        if (isBlankLoginJson(json)) return false;
        return writeString(getLoginFile(), json);
    }

    /** 从 login.txt 读取登录信息(JSON字符串)，失败/为空返回 null */
    public static String loadLoginFile() {
        String content = readString(getLoginFile());
        return (content == null || content.isEmpty()) ? null : content;
    }

    /** 通用写文件：把字符串写入指定文件，返回是否成功 */
    public static boolean writeString(File file, String content) {
        if (file == null) return false;
        try {
            java.io.FileWriter writer = new java.io.FileWriter(file);
            writer.write(content);
            writer.close();
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    /** 保存登录信息(JSON字符串)到 LoginData.txt，返回是否成功。空内容一律拒写，避免覆盖原有的有效备份 */
    public static boolean saveLoginData(String json) {
        if (isBlankLoginJson(json)) return false;
        return writeString(getLoginDataFile(), json);
    }

    /**
     * 判断要写入的登录信息是不是"空的"。
     * <p>
     * 真实事故：登录数据为空时（比如没登录就去备份、或粘贴了一份 cookies 为空的 JSON）
     * 也会写文件，把原来能用的 login.txt / LoginData.txt 覆盖掉，登录信息就这么丢了。
     * 这里做最后一道兜底：明显空/无效的内容不写。
     */
    public static boolean isBlankLoginJson(String json) {
        if (json == null) return true;
        String trimmed = json.trim();
        if (trimmed.isEmpty() || "{}".equals(trimmed) || "null".equals(trimmed)) return true;
        // {"cookies":"","refresh_token":""} 这种"结构完整但内容是空"的也要拒写。
        // 用 JSON 解析判断（而不是正则）：正则会因为字段顺序不同、带换行/缩进而漏判。
        try {
            org.json.JSONObject object = new org.json.JSONObject(trimmed);
            String cookies = object.optString("cookies", "");
            return cookies.trim().isEmpty();
        } catch (Exception e) {
            // 不是 JSON：交给上层/读取端去兜底，这里不擅自判定为空
            return false;
        }
    }

    /** 从 LoginData.txt 读取登录信息(JSON字符串)，失败返回 null */
    public static String loadLoginData() {
        return readString(getLoginDataFile());
    }

    /**
     * 检测 /Documents/BiliClient 内是否存在可用的备份文件（setting.txt / guide.txt / SearchRecords.txt 非空）
     */
    public static boolean hasBackupFiles() {
        String setting = readString(getSettingFile());
        if (setting != null && !setting.isEmpty()) return true;
        String guide = readString(getGuideFile());
        if (guide != null && !guide.isEmpty()) return true;
        String search = readString(getSearchRecordsFile());
        return search != null && !search.isEmpty();
    }

    public static String getFileFirstName(String file) {
        for (int i = 0; i < file.length(); i++) {
            if (file.charAt(i) == '.') {
                return file.substring(0, i);
            }
        }
        return "fail";
    }
}
