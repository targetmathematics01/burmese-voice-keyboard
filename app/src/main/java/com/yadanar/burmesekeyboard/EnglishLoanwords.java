package com.yadanar.burmesekeyboard;

/**
 * Restores unambiguous Burmese phonetic transliterations of English words back to original English
 * when the fine-tuned acoustic model emits Burmese script for common English vocabulary.
 * Only multi-syllable, zero-ambiguity English loanwords are listed so native Burmese words are untouched.
 */
final class EnglishLoanwords {
    private static final String[][] RULES = {
        {"အက်ပလီကေးရှင်း", "application"},
        {"အင်စတာဂရမ်", "Instagram"},
        {"တယ်လီဂရမ်", "Telegram"},
        {"မက်ဆင်ဂျာ", "Messenger"},
        {"ဖေ့စ်ဘွတ်ခ်", "Facebook"},
        {"ဖေ့စ်ဘွတ်", "Facebook"},
        {"ဖေ့စ်ဘုတ်", "Facebook"},
        {"ဖေ့ဘွတ်", "Facebook"},
        {"ဖေ့ဘုတ်", "Facebook"},
        {"ယူကျူ့ဘ်", "YouTube"},
        {"ယူကျူ့", "YouTube"},
        {"ယူကျု", "YouTube"},
        {"ဂူဂဲလ်", "Google"},
        {"ဗိုက်ဘာ", "Viber"},
        {"တစ်တော့ခ်", "TikTok"},
        {"တစ်တော့က်", "TikTok"},
        {"ဝိုင်ဖိုင်", "WiFi"},
        {"အင်တာနက်", "internet"},
        {"အွန်လိုင်း", "online"},
        {"အော့ဖ်လိုင်း", "offline"},
        {"ဂျီမေးလ်", "Gmail"},
        {"အီးမေးလ်", "email"},
        {"ဒေါင်းလုပ်ဒ်", "download"},
        {"ဒေါင်းလုဒ်", "download"},
        {"ဒေါင်းလုပ်", "download"},
        {"အပ်လုပ်ဒ်", "upload"},
        {"အပ်လုဒ်", "upload"},
        {"အပ်လုပ်", "upload"},
        {"ဆော့ဖ်ဝဲလ်", "software"},
        {"ဆော့ဖ်ဝဲ", "software"},
        {"ဆော့ဝဲ", "software"},
        {"ဟာ့ဒ်ဝဲလ်", "hardware"},
        {"ဟာ့ဒ်ဝဲ", "hardware"},
        {"ကွန်ပျူတာ", "computer"},
        {"လက်တော့ပ်", "laptop"},
        {"ပတ်စ်ဝါ့ဒ်", "password"},
        {"အကောင့်", "account"},
        {"ပရိုဖိုင်", "profile"},
        {"ကွန်မန့်", "comment"},
        {"ဝက်ဘ်ဆိုက်", "website"},
        {"ဝက်ဆိုက်", "website"},
        {"ဘရောက်ဇာ", "browser"},
        {"ဗီဒီယို", "video"},
        {"အော်ဒီယို", "audio"},
        {"မိုက်ခရိုဖုန်း", "microphone"},
        {"စပီကာ", "speaker"},
        {"ကင်မရာ", "camera"},
        {"ဘက်ထရီ", "battery"},
        {"ချာဂျာ", "charger"},
        {"မီတင်", "meeting"},
        {"ပရောဂျက်", "project"},
        {"ဖိုင်နယ်", "final"},
        {"စီစတမ်", "system"},
        {"ဆာဗာ", "server"},
        {"ဒေတာဘေ့စ်", "database"},
        {"ဒေတာ", "data"},
        {"ကီးဘုတ်", "keyboard"},
        {"စတေးတပ်စ်", "Status"},
        {"စတေးတပ်", "Status"},
        {"စတေတပ်စ်", "Status"},
        {"စတေတပ်", "Status"},
        {"စတေးတတ်", "Status"},
        {"စတေးတက်", "Status"},
        {"အန်ဒရွိုက်", "Android"},
        {"အန်ဒရိုက်", "Android"},
        {"အပ်ဒိတ်", "update"},
        {"မက်ဆေ့ချ်", "message"},
        {"မက်ဆေ့", "message"},
        {"သိုင်းကျူး", "Thank you"},
        {"ဟယ်လို", "Hello"},
        {"ဆောရီး", "Sorry"},
        {"အိုကေ", "OK"},
    };

    private EnglishLoanwords() {}

    static String restore(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String result = text;
        for (String[] rule : RULES) {
            String myanmar = rule[0];
            if (result.contains(myanmar)) {
                result = result.replace(myanmar, " " + rule[1] + " ");
            }
        }
        return result;
    }
}
