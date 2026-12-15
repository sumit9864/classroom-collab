package com.classroom;

import com.classroom.ui.LoginScreen;
import javafx.application.Application;
import javafx.stage.Stage;

/** Plain main class so java -jar can load the JavaFX runtime bundled by Maven Shade. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        Application.launch(Desktop.class, args);
    }

    public static final class Desktop extends Application {
        @Override
        public void start(Stage stage) {
            stage.setTitle("Classroom Collaboration");
            stage.setScene(new LoginScreen().buildScene(stage));
            stage.setMaximized(true);
            stage.show();
        }
    }
}
