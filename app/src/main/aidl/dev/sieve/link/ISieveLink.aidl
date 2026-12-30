// Lets the one app the user linked add page rules to Sieve. See LinkedRules for the format.
// Ultimate Blocker has a copy of this file, so only ever add methods at the end.
package dev.sieve.link;

import dev.sieve.link.ISieveLinkListener;

interface ISieveLink {
    /** Replaces the linked app's rules. Returns a LinkStatus name; the listener hears of later ones. */
    String update(String rules, ISieveLinkListener listener);

    /** A LinkStatus name. */
    String status();
}
