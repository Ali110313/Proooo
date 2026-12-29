package com.example.dailytasks;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Paint;
import android.icu.text.SimpleDateFormat;
import android.icu.util.ULocale;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;

public class MainActivity extends Activity {
    // هر کار: title, date (روز شروع), daily, done (روزهای انجام‌شده)
    private JSONArray tasks;
    private SharedPreferences prefs;
    private LocalDate day = LocalDate.now();
    private TextView dateView;
    private TextView progress;
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) day = LocalDate.parse(state.getString("day", day.toString()));
        prefs = getSharedPreferences("tasks", MODE_PRIVATE);
        try {
            tasks = new JSONArray(prefs.getString("items", "[]"));
        } catch (JSONException e) {
            tasks = new JSONArray();
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setFitsSystemWindows(true);
        root.setPadding(32, 32, 32, 32);

        LinearLayout nav = new LinearLayout(this);
        nav.addView(button("روز قبل", v -> move(-1)));
        dateView = new TextView(this);
        dateView.setGravity(Gravity.CENTER);
        dateView.setTextSize(17);
        dateView.setOnClickListener(v -> {
            day = LocalDate.now();
            render();
        });
        nav.addView(dateView, new LinearLayout.LayoutParams(0, -1, 1));
        nav.addView(button("روز بعد", v -> move(1)));
        root.addView(nav);

        progress = new TextView(this);
        progress.setPadding(0, 24, 0, 24);
        root.addView(progress);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        root.addView(button("+ کار جدید", v -> edit(null)));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("day", day.toString());
    }

    private Button button(String text, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(action);
        return b;
    }

    private void move(int days) {
        day = day.plusDays(days);
        render();
    }

    private String persianDate() {
        Date date = Date.from(day.atStartOfDay(ZoneId.systemDefault()).toInstant());
        String text = new SimpleDateFormat("EEEE d MMMM", new ULocale("fa_IR@calendar=persian"))
                .format(date);
        return day.equals(LocalDate.now()) ? "امروز\n" + text : text;
    }

    private boolean visible(JSONObject t) {
        LocalDate start = LocalDate.parse(t.optString("date"));
        return t.optBoolean("daily") ? !day.isBefore(start) : day.equals(start);
    }

    private void render() {
        dateView.setText(persianDate());
        list.removeAllViews();
        int total = 0;
        int finished = 0;
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t == null || !visible(t)) continue;
            final int index = i;
            boolean done = t.optJSONObject("done").has(day.toString());
            total++;
            if (done) finished++;

            CheckBox box = new CheckBox(this);
            box.setText(t.optString("title") + (t.optBoolean("daily") ? "  (هر روز)" : ""));
            box.setTextSize(18);
            box.setPadding(16, 24, 16, 24);
            box.setChecked(done);
            if (done) box.setPaintFlags(box.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            box.setOnClickListener(v -> toggle(t, box.isChecked()));
            box.setOnLongClickListener(v -> {
                actions(index);
                return true;
            });
            list.addView(box);
        }
        progress.setText(total == 0 ? "کاری ثبت نشده است"
                : finished + " از " + total + " انجام شد  (برای ویرایش، نگه دارید)");
    }

    private void toggle(JSONObject t, boolean done) {
        try {
            if (done) t.getJSONObject("done").put(day.toString(), true);
            else t.getJSONObject("done").remove(day.toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        save();
    }

    private void actions(int index) {
        new AlertDialog.Builder(this)
                .setItems(new String[]{"ویرایش", "حذف"}, (d, which) -> {
                    if (which == 0) edit(tasks.optJSONObject(index));
                    else confirmDelete(index);
                })
                .show();
    }

    private void confirmDelete(int index) {
        boolean daily = tasks.optJSONObject(index).optBoolean("daily");
        new AlertDialog.Builder(this)
                .setMessage(daily ? "این کار از همه‌ی روزها حذف شود؟" : "این کار حذف شود؟")
                .setPositiveButton("حذف", (d, w) -> {
                    tasks.remove(index);
                    save();
                })
                .setNegativeButton("انصراف", null)
                .show();
    }

    private void edit(JSONObject existing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        form.setPadding(48, 16, 48, 0);
        EditText title = new EditText(this);
        title.setHint("عنوان کار");
        CheckBox daily = new CheckBox(this);
        daily.setText("هر روز تکرار شود");
        if (existing != null) {
            title.setText(existing.optString("title"));
            daily.setChecked(existing.optBoolean("daily"));
        }
        form.addView(title);
        form.addView(daily);

        new AlertDialog.Builder(this)
                .setView(form)
                .setPositiveButton("ذخیره", (d, w) -> {
                    String text = title.getText().toString().trim();
                    if (text.isEmpty()) return;
                    try {
                        JSONObject t = existing;
                        if (t == null) {
                            t = new JSONObject()
                                    .put("date", day.toString())
                                    .put("done", new JSONObject());
                            tasks.put(t);
                        }
                        t.put("title", text).put("daily", daily.isChecked());
                    } catch (JSONException e) {
                        throw new IllegalStateException(e);
                    }
                    save();
                })
                .setNegativeButton("انصراف", null)
                .show();
    }

    private void save() {
        prefs.edit().putString("items", tasks.toString()).apply();
        render();
    }
}
