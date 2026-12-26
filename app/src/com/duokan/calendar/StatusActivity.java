package com.duokan.calendar;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 状态面板（唯一的用户界面）。
 *
 * 显示：
 *  - 今天日期与农历
 *  - 上次更新日期
 *  - 每日更新时间
 *  - 「立即更新」按钮（手动触发一次完整更新）
 */
public class StatusActivity extends Activity {
    private static final String TAG = "StatusAct";

    private TextView info;
    private ExecutorService es = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 50, 40, 40);

        TextView title = new TextView(this);
        title.setText("日历息屏");
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        info = new TextView(this);
        info.setTextSize(15);
        info.setPadding(0, 40, 0, 40);
        root.addView(info);

        Button btn = new Button(this);
        btn.setText("立即更新（会重启设备）");
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btn.setEnabled(false);
                info.setText("正在更新…（设备将重启进入 recovery 安装）\n\n" + describe());
                es.submit(new Runnable() {
                    @Override
                    public void run() {
                        final boolean ok = CalendarUpdater.run(getApplicationContext(), true);
                        Log.i(TAG, "manual update ok=" + ok);
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            @Override
                            public void run() {
                                btn.setEnabled(true);
                                info.setText("更新结果：" + (ok ? "已触发重启安装" : "失败")
                                        + "\n\n" + describe());
                            }
                        });
                    }
                });
            }
        });
        root.addView(btn);

        setContentView(root);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        es.shutdown();
        super.onDestroy();
    }

    private void refresh() {
        if (info == null) return;
        info.setText(describe());
    }

    private String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("今天：").append(StateStore.today()).append('\n');
        try {
            java.util.Calendar c = java.util.Calendar.getInstance();
            LunarCalendar.Lunar l = LunarCalendar.fromSolar(
                    c.get(java.util.Calendar.YEAR),
                    c.get(java.util.Calendar.MONTH) + 1,
                    c.get(java.util.Calendar.DAY_OF_MONTH));
            sb.append("农历：").append(l.monthName()).append(l.dayName())
                    .append("　").append(l.ganZhi()).append("年（")
                    .append(l.animal()).append("年）\n");
        } catch (Throwable ignore) {
        }
        sb.append('\n');
        sb.append("上次更新：").append(StateStore.lastUpdateDay(this)).append('\n');
        sb.append("今日状态：").append(StateStore.isUpdatedToday(this) ? "已更新 ✓" : "未更新").append('\n');
        sb.append("失败计数：").append(StateStore.failCount(this))
                .append(" / ").append(StateStore.MAX_FAIL).append('\n');
        sb.append('\n');
        sb.append("每日自动更新时间：05:10\n");
        sb.append("更新时间：").append(new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss").format(new java.util.Date())).append('\n');
        return sb.toString();
    }
}
