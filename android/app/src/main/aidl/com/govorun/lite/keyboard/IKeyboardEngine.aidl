package com.govorun.lite.keyboard;

import android.os.ParcelFileDescriptor;
import com.govorun.lite.keyboard.IKeyboardClient;

oneway interface IKeyboardEngine {
    void attach(IKeyboardClient client);
    void detach(IKeyboardClient client);
    void setVolumeAvailable(IKeyboardClient client, boolean available);
    void prepare(IKeyboardClient client, long editor, String packageName, int inputType, int imeOptions);
    void discardPreparation(IKeyboardClient client);
    void start(IKeyboardClient client, long request, long editor, String packageName, int inputType, int imeOptions, int fieldId,
        in @nullable ParcelFileDescriptor fixture, int trigger, @nullable String style);
    void stop(IKeyboardClient client, long request, boolean improve);
    void cancel(IKeyboardClient client, long request);
    void inserted(IKeyboardClient client, long delivery, boolean accepted);
    void improve(IKeyboardClient client, long request, String packageName, int inputType, int imeOptions, String text, @nullable String style);
    void cancelImprovement(IKeyboardClient client, long request);
    void setDictationStyle(IKeyboardClient client, long request, String style);
}
