package stapel.chat.model

import stapel.chat.api.model.AttachmentResponse

/**
 * True when the server names this attachment but gives no link to it, because it could not establish that the file may
 * be opened from here (`meta_reason` `not_authorized`): there is nothing to load, and its name, type and size are
 * still told. A later update of the message may bring the link. An attachment without a link for another reason (a
 * kind that is not a file, a server that gives none) is false.
 */
public val AttachmentResponse.isLinkWithheld: Boolean
    get() = metaReason == NOT_AUTHORIZED && href.isNullOrBlank() && variants.isNullOrEmpty()

/**
 * True when the server says that the file is not in storage any more (`meta_reason` `unknown_ref`): its author deleted
 * it, or it was taken down. It stays so, whether or not the attachment still has a link.
 */
public val AttachmentResponse.isFileGone: Boolean
    get() = metaReason == UNKNOWN_REF

/** There is nothing to open: the link is withheld ([isLinkWithheld]) or the file is gone ([isFileGone]). */
public val AttachmentResponse.isUnavailable: Boolean
    get() = isLinkWithheld || isFileGone

private const val NOT_AUTHORIZED = "not_authorized"
private const val UNKNOWN_REF = "unknown_ref"
