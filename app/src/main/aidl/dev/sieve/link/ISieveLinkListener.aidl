package dev.sieve.link;

oneway interface ISieveLinkListener {
    /** Whether Sieve can block pages now: a LinkStatus name. */
    void onStatus(String status);

    /** A page the rules of group block is in front of the user, in the browser app. */
    void onBlocked(String group, String url, String app);
}
