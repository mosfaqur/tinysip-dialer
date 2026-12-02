package com.tinysip.dialer.model;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.provider.ContactsContract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fast contact loader merging local SIP contacts with Android's ContactsContract
 * without regex allocations per row.
 */
public final class ContactsHelper {
    private ContactsHelper() {}

    public static boolean hasPermission(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        return ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    public static List<SipContact> loadAll(Context ctx) {
        List<SipContact> local = SipContact.loadLocal(ctx);
        List<SipContact> result = new ArrayList<>(local.size() + 256);
        result.addAll(local);
        Set<String> seen = new HashSet<>(256);
        for (SipContact c : local) {
            seen.add(makeDedupKey(c.name, c.target));
        }

        if (hasPermission(ctx)) {
            ContentResolver cr = ctx.getContentResolver();
            try (Cursor cur = cr.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    ContactsContract.CommonDataKinds.Phone.NUMBER + " IS NOT NULL",
                    null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC")) {
                if (cur != null) {
                    while (cur.moveToNext()) {
                        String name = cur.getString(0);
                        String num = cur.getString(1);
                        if (name == null || num == null) continue;
                        String cleanNum = stripFormatting(num);
                        if (cleanNum.isEmpty()) continue;
                        if (seen.add(makeDedupKey(name, cleanNum))) {
                            result.add(new SipContact(name, cleanNum, false));
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            try (Cursor cur = cr.query(
                    ContactsContract.Data.CONTENT_URI,
                    new String[]{
                            ContactsContract.Data.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.SipAddress.SIP_ADDRESS
                    },
                    ContactsContract.Data.MIMETYPE + " = ? AND "
                            + ContactsContract.CommonDataKinds.SipAddress.SIP_ADDRESS + " IS NOT NULL",
                    new String[]{ContactsContract.CommonDataKinds.SipAddress.CONTENT_ITEM_TYPE},
                    null)) {
                if (cur != null) {
                    while (cur.moveToNext()) {
                        String name = cur.getString(0);
                        String sip = cur.getString(1);
                        if (name == null || sip == null) continue;
                        String trimmed = sip.trim();
                        if (!trimmed.isEmpty() && seen.add(makeDedupKey(name, trimmed))) {
                            result.add(new SipContact(name, trimmed, false));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        Collections.sort(result, new Comparator<SipContact>() {
            @Override
            public int compare(SipContact a, SipContact b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return result;
    }

    public static String lookupName(Context ctx, String target) {
        if (target == null || target.isEmpty()) return "";
        String needle = normalizeKey(target);
        for (SipContact c : SipContact.loadLocal(ctx)) {
            if (normalizeKey(c.target).equalsIgnoreCase(needle)) {
                return c.name;
            }
        }
        return "";
    }

    private static String makeDedupKey(String name, String target) {
        return name.trim().toLowerCase(Locale.US) + "|" + normalizeKey(target);
    }

    private static String stripFormatting(String s) {
        int len = s.length();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            char ch = s.charAt(i);
            if (ch != ' ' && ch != '-' && ch != '(' && ch != ')' && ch != '\t') {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String normalizeKey(String s) {
        String t = s.trim();
        if (t.startsWith("sip:") || t.startsWith("sips:")) {
            int colon = t.indexOf(':');
            t = t.substring(colon + 1);
        }
        int at = t.indexOf('@');
        if (at > 0) t = t.substring(0, at);
        return stripFormatting(t).toLowerCase(Locale.US);
    }
}
