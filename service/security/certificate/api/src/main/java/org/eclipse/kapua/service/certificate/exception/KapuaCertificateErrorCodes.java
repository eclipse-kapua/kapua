/*******************************************************************************
 * Copyright (c) 2017, 2022 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Eurotech - initial API and implementation
 *******************************************************************************/
package org.eclipse.kapua.service.certificate.exception;

import org.eclipse.kapua.KapuaErrorCode;
import org.eclipse.kapua.service.certificate.Certificate;
import org.eclipse.kapua.service.certificate.CertificateUsage;

public enum KapuaCertificateErrorCodes implements KapuaErrorCode {

    /**
     * Error while handling a {@link Certificate}
     *
     * @since 1.0.0
     */
    CERTIFICATE_ERROR,

    /**
     * {@link Certificate} is used for a {@link CertificateUsage} that is not assigned to it
     *
     * @since 2.1.0
     */
    CERTIFICATE_NOT_FOR_USAGE,

    /**
     * Error while handling a {@link Certificate#getPrivateKey()}
     *
     * @since 1.0.0
     */
    PRIVATE_KEY_ERROR,

    /**
     * The given {@link Certificate} does not have a {@link Certificate#getPrivateKey()} and therefore cannot be used.
     *
     * @since 2.1.0
     */
    PRIVATE_KEY_NOT_PRESENT,

    /**
     * Singing of a content errors for some reasons
     *
     * @since 2.1.0
     */
    SIGNING_ERROR
}
