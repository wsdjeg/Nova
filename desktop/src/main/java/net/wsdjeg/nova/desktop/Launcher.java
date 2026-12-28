package net.wsdjeg.nova.desktop;

import javafx.application.Application;

/**
 * 桌面端入口（JavaFX）
 *
 * 这个类**不继承** javafx.application.Application：
 * 当 JavaFX 在 classpath（而不是 module path）上运行时，若 main 方法所在的类
 * 继承 Application，JVM 会检查 java.javafx 模块并报
 * "JavaFX runtime components are missing"。
 * 用一个普通类转调 Application.launch 是官方推荐的规避方式。
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        Application.launch(DesktopApp.class, args);
    }
}

