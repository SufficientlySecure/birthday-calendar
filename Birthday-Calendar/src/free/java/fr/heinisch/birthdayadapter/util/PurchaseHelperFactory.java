/*
 * Copyright (C) 2025-2026 Matthias Heinisch <birthdayadapter@heinisch.fr>
 *
 * This file is part of Birthday Adapter.
 *
 * Birthday Adapter is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Birthday Adapter is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Birthday Adapter.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package fr.heinisch.birthdayadapter.util;

public class PurchaseHelperFactory {
    private static volatile IPurchaseHelper sInstance;

    /**
     * Returns the shared helper. Every helper owns a BillingClient connection, so creating one per
     * screen leaked connections that were never closed.
     */
    public static IPurchaseHelper create() {
        if (sInstance == null) {
            synchronized (PurchaseHelperFactory.class) {
                if (sInstance == null) {
                    sInstance = new PurchaseHelperImpl();
                }
            }
        }
        return sInstance;
    }
}
