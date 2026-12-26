package net.wsdjeg.nova;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import java.util.List;

/**
 * Provider 下拉选择器适配器：数据仍是 provider 模块名，只把画出来的文字换成展示名
 *
 * 为什么不直接把展示名塞进数据列表：模块名是所有接口的主键 ——
 * providerNames.get(position) 会被写进会话、提交给 PUT /session/:id/provider、
 * 作为 GET /quota?provider= 的参数。渲染与取值分开之后，选中项的取值逻辑
 * 完全不用改，只有呈现的一层被替换。
 *
 * 未声明 display_name（或映射尚未拉到）时 {@link LabelResolver} 原样返回模块名，
 * 因此"留空 / 服务端默认"这类占位项也会原样透传，不会变成空字符串。
 *
 * 空字符串条目（每会话 ASR 引擎选择器下标 0 = "跟随服务端默认"）也要交给
 * resolver：那一条没有模块名可显示，只能由调用方给出占位文案；直接 return
 * 会让 Spinner 里出现一行空白。
 */
public class ProviderLabelAdapter extends ArrayAdapter<String> {

    /** 模块名 -> 展示名解析器：未知或未声明时必须原样返回模块名 */
    public interface LabelResolver {
        String label(String providerName);
    }

    private final LabelResolver resolver;

    public ProviderLabelAdapter(Context context, int resource, List<String> objects,
                                LabelResolver resolver) {
        super(context, resource, objects);
        this.resolver = resolver;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        return applyLabel(super.getView(position, convertView, parent), position);
    }

    @Override
    public View getDropDownView(int position, View convertView, ViewGroup parent) {
        return applyLabel(super.getDropDownView(position, convertView, parent), position);
    }

    /** 把 ArrayAdapter 原本填入的模块名替换成展示名（未知时保持原值） */
    private View applyLabel(View view, int position) {
        if (!(view instanceof TextView)) {
            return view;
        }
        String name = getItem(position);
        if (name == null) {
            return view;
        }
        // 空串条目不跳过：resolver 会给它一个占位文案（如"跟随服务端默认"），
        // 否则 Spinner 中那一行是空白
        String label = resolver != null ? resolver.label(name) : name;
        ((TextView) view).setText(label != null && !label.isEmpty() ? label : name);
        return view;
    }
}

