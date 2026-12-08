package com.borrowbuddy.app.model

/**
 * Supported legal & policy document types viewable in [com.borrowbuddy.app.LegalDocumentActivity].
 */
enum class LegalDocumentType {
    PRIVACY_POLICY,
    TERMS_AND_CONDITIONS
}

/**
 * Styled paragraph block inside a [LegalSection].
 */
sealed class LegalParagraph {
    data class Body(val text: String) : LegalParagraph()
    data class Subheading(val text: String) : LegalParagraph()
    data class Bullet(val text: String) : LegalParagraph()
}

/**
 * Numbered section within a [LegalDocument].
 */
data class LegalSection(
    val heading: String,
    val paragraphs: List<LegalParagraph>
)

/**
 * Complete legal document representation rendered cleanly in the reusable legal viewer.
 */
data class LegalDocument(
    val type: LegalDocumentType,
    val title: String,
    val version: String,
    val effectiveDate: String,
    val summary: String,
    val sections: List<LegalSection>,
    val footerNote: String,
    val supportEmail: String
)

/**
 * Single source of truth for BorrowBuddy Privacy Policy and Terms & Conditions (v1.0).
 *
 * Text reflects actual implemented app behavior, storage, third-party infrastructure,
 * location handling, and current operational limitations.
 */
object LegalDocuments {

    const val CURRENT_POLICY_VERSION = "1.0"
    const val EFFECTIVE_DATE = "8 December 2026"
    const val SUPPORT_EMAIL = "customartistry12@gmail.com"

    fun getDocument(type: LegalDocumentType): LegalDocument {
        return when (type) {
            LegalDocumentType.PRIVACY_POLICY -> privacyPolicy()
            LegalDocumentType.TERMS_AND_CONDITIONS -> termsAndConditions()
        }
    }

    fun privacyPolicy(): LegalDocument = LegalDocument(
        type = LegalDocumentType.PRIVACY_POLICY,
        title = "Privacy Policy",
        version = CURRENT_POLICY_VERSION,
        effectiveDate = EFFECTIVE_DATE,
        summary = "How BorrowBuddy collects, displays, stores, and protects account, listing, exchange, image, and location information.",
        sections = listOf(
            LegalSection(
                heading = "1. Introduction",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "BorrowBuddy is a campus-oriented application designed to help students list, discover, borrow, and lend items within their college community."
                    ),
                    LegalParagraph.Body(
                        "This Privacy Policy explains what information BorrowBuddy collects, how that information is used, who may access it, and how it is handled. Note that account creation currently accepts valid email addresses without automated university domain or student-ID verification."
                    ),
                    LegalParagraph.Body(
                        "By creating an account and using BorrowBuddy, you acknowledge that you have read this Privacy Policy."
                    )
                )
            ),
            LegalSection(
                heading = "2. Information We Collect",
                paragraphs = listOf(
                    LegalParagraph.Subheading("2.1 Account Information (Private)"),
                    LegalParagraph.Body(
                        "When you register, BorrowBuddy stores private account details in Firebase Authentication and your private Firestore user document:"
                    ),
                    LegalParagraph.Bullet("Full name"),
                    LegalParagraph.Bullet("Email address"),
                    LegalParagraph.Bullet("Firebase Authentication user identifier (UID)"),
                    LegalParagraph.Bullet("Profile image URL, if provided"),
                    LegalParagraph.Bullet("Account creation timestamp and account status field"),
                    LegalParagraph.Subheading("2.2 Public Profile Information"),
                    LegalParagraph.Body(
                        "Your public student profile separates public identity fields from your private email and may contain:"
                    ),
                    LegalParagraph.Bullet("Display name"),
                    LegalParagraph.Bullet("College or campus label, academic department, and year/semester"),
                    LegalParagraph.Bullet("Optional short bio"),
                    LegalParagraph.Bullet("Profile photograph"),
                    LegalParagraph.Bullet("Campus verification badge status (false by default until separately verified)"),
                    LegalParagraph.Bullet("Completed lending/borrowing counts and peer rating summary, when available"),
                    LegalParagraph.Subheading("2.3 Item Listings & Glance Campus Requests"),
                    LegalParagraph.Body(
                        "When you publish an item listing, BorrowBuddy stores listing title, description, category, condition, pricing and security deposit labels, maximum borrowing duration, availability status and optional scheduled window bounds, pickup zone name/identifier, item photographs, and owner name, UID, and department metadata."
                    ),
                    LegalParagraph.Body(
                        "When you post a peer item request (\"Glance\" / Request Item broadcast), BorrowBuddy stores the requested item name, description, category, quantity, needed-by timeframe, selected location text, and your requester name and UID."
                    ),
                    LegalParagraph.Body(
                        "Listings, public profiles, and Glance requests are readable by any signed-in BorrowBuddy user."
                    ),
                    LegalParagraph.Subheading("2.4 Borrowing, Exchange & Notification Records"),
                    LegalParagraph.Body(
                        "When a borrowing request or exchange is created, BorrowBuddy stores:"
                    ),
                    LegalParagraph.Bullet("Listing snapshot details (title, category, pricing, security deposit, pickup zone, and photo URL)"),
                    LegalParagraph.Bullet("Borrower and owner identifiers, names, and departments"),
                    LegalParagraph.Bullet("Selected borrowing duration and agreed return summary"),
                    LegalParagraph.Bullet("Optional borrower note attached to the request"),
                    LegalParagraph.Bullet("Exchange status, lifecycle timestamps (creation, acceptance, decline, handover, return initiation, completion, cancellation), and handover verification method/PIN details"),
                    LegalParagraph.Bullet("A separate borrower-only handover secret containing the 4-digit handover PIN (isolated from the item owner until verification)"),
                    LegalParagraph.Bullet("Exchange status notifications delivered to the owner or borrower in Firestore"),
                    LegalParagraph.Subheading("2.5 Location Information"),
                    LegalParagraph.Body(
                        "BorrowBuddy declares foreground location permissions only (fine and coarse location) and may request permission while you use distance discovery or filtering features:"
                    ),
                    LegalParagraph.Bullet("Location lookups are one-shot foreground checks only; BorrowBuddy does not track location in the background."),
                    LegalParagraph.Bullet("Device GPS coordinates are kept transiently in memory to calculate distances and are not saved to Firestore, SharedPreferences, or local files."),
                    LegalParagraph.Bullet("Pickup zones selected for listings reference predefined campus landmark names and identifiers rather than your live device GPS coordinates."),
                    LegalParagraph.Body(
                        "You can grant or revoke location permission at any time in your device settings."
                    )
                )
            ),
            LegalSection(
                heading = "3. How We Use Your Information",
                paragraphs = listOf(
                    LegalParagraph.Body("BorrowBuddy uses collected information to:"),
                    LegalParagraph.Bullet("Create and authenticate accounts via Firebase Authentication"),
                    LegalParagraph.Bullet("Display public profiles, available listings, and Glance item requests"),
                    LegalParagraph.Bullet("Coordinate borrowing requests, owner responses, QR/PIN handover verification, and return confirmation"),
                    LegalParagraph.Bullet("Deliver in-app exchange status notifications and maintain exchange history"),
                    LegalParagraph.Bullet("Calculate approximate distances between your foreground device location and predefined campus pickup zones"),
                    LegalParagraph.Bullet("Enforce server-side Firestore access controls and troubleshoot errors")
                )
            ),
            LegalSection(
                heading = "4. Third-Party Services & Local Device Caching",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "Private account data (such as your email address) is isolated from other users, while core peer lending features share public profiles, listings, and Glance requests with signed-in users and exchange details with the participating owner and borrower."
                    ),
                    LegalParagraph.Body(
                        "BorrowBuddy relies on external infrastructure and device libraries, each governed by its own terms and privacy practices:"
                    ),
                    LegalParagraph.Bullet("Firebase (Authentication & Cloud Firestore) for user authentication, database storage, and security rule enforcement"),
                    LegalParagraph.Bullet("Cloudinary for direct HTTPS image uploads and remote hosting of profile and listing photos (unsigned uploads without delete credentials mean replaced or deleted listing images are not automatically removed from Cloudinary by the mobile app)"),
                    LegalParagraph.Bullet("Google Play Services (Fused Location Provider and ML Kit Barcode Scanner) for foreground location lookups and on-device QR code scanning"),
                    LegalParagraph.Body(
                        "On your device, BorrowBuddy also caches haptic settings and read-notification IDs in SharedPreferences, stores compressed copies of avatars and listing photos in app-private internal storage, uses Glide disk caching for remote images, and logs repository errors via Android system logs. Standard Android app backup is enabled in the manifest. BorrowBuddy does not include third-party advertising, behavioral analytics, or crash-reporting telemetry SDKs."
                    )
                )
            ),
            LegalSection(
                heading = "5. Data Security",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "BorrowBuddy uses Firebase Authentication and Firestore Security Rules to separate private account records and borrower handover secrets from public data and enforce participant-only exchange access."
                    ),
                    LegalParagraph.Body(
                        "No mobile application or electronic storage system can guarantee absolute security. Keep your login credentials and 4-digit handover PIN private, and report suspected unauthorized access to BorrowBuddy Support."
                    )
                )
            ),
            LegalSection(
                heading = "6. Data Retention & Account Deletion",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "Account, profile, listing, notification, and exchange records are retained to operate the app and preserve accurate lending history."
                    ),
                    LegalParagraph.Body(
                        "Self-service account or profile deletion is not currently available inside the mobile app UI, and Firestore security rules block client deletion of user profiles, exchange records, and notifications. Listing owners may pause or resume item availability in the app. If you need assistance requesting data or account removal, please contact BorrowBuddy Support."
                    )
                )
            ),
            LegalSection(
                heading = "7. Your Choices and Rights",
                paragraphs = listOf(
                    LegalParagraph.Body("Within the current app, you may:"),
                    LegalParagraph.Bullet("Update your editable profile details and profile photo"),
                    LegalParagraph.Bullet("Update your password or send a password reset email from Privacy & Security"),
                    LegalParagraph.Bullet("Pause or resume availability of your own item listings"),
                    LegalParagraph.Bullet("Manage location permissions and haptic preferences on your device"),
                    LegalParagraph.Bullet("Sign out and stop using BorrowBuddy, or email support regarding deletion/data questions")
                )
            ),
            LegalSection(
                heading = "8. Children's Privacy",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "BorrowBuddy is designed for college community users and is not intended for or directed at children."
                    )
                )
            ),
            LegalSection(
                heading = "9. Changes to This Policy",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "This Privacy Policy may be updated when application functionality, third-party integrations, or data practices change. The active version and effective date will be shown inside BorrowBuddy, and material updates may require renewed acknowledgement in a future release."
                    )
                )
            ),
            LegalSection(
                heading = "10. Contact",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "For privacy questions or data deletion requests, contact BorrowBuddy Support at:"
                    ),
                    LegalParagraph.Body(SUPPORT_EMAIL)
                )
            )
        ),
        footerNote = "By using BorrowBuddy, you acknowledge that you have read this Privacy Policy v$CURRENT_POLICY_VERSION and understand how your information is handled.",
        supportEmail = SUPPORT_EMAIL
    )

    fun termsAndConditions(): LegalDocument = LegalDocument(
        type = LegalDocumentType.TERMS_AND_CONDITIONS,
        title = "Terms & Conditions",
        version = CURRENT_POLICY_VERSION,
        effectiveDate = EFFECTIVE_DATE,
        summary = "Community rules, listing and borrowing responsibilities, handover verification, and platform limitations.",
        sections = listOf(
            LegalSection(
                heading = "1. Introduction",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "Welcome to BorrowBuddy. BorrowBuddy is a campus-oriented platform intended to help students lend, borrow, and discover items within a college community."
                    ),
                    LegalParagraph.Body(
                        "By creating an account or using the application, you agree to follow these Terms & Conditions. If you do not agree with these terms, you should not use BorrowBuddy."
                    )
                )
            ),
            LegalSection(
                heading = "2. User Responsibilities",
                paragraphs = listOf(
                    LegalParagraph.Body("By using BorrowBuddy, you agree to:"),
                    LegalParagraph.Bullet("Provide accurate account and profile information"),
                    LegalParagraph.Bullet("Use the application responsibly and respectfully"),
                    LegalParagraph.Bullet("Avoid creating misleading, fraudulent, or inappropriate listings or requests"),
                    LegalParagraph.Bullet("Communicate honestly with other users"),
                    LegalParagraph.Bullet("Respect the property and rights of other students"),
                    LegalParagraph.Bullet("Follow agreed borrowing and return conditions"),
                    LegalParagraph.Body("You are responsible for activities performed through your account.")
                )
            ),
            LegalSection(
                heading = "3. Item Listings and Ownership",
                paragraphs = listOf(
                    LegalParagraph.Body("Users who list items must:"),
                    LegalParagraph.Bullet("Have the right or permission to lend the listed item"),
                    LegalParagraph.Bullet("Provide accurate descriptions, photographs, pricing/deposit terms, and maximum duration settings"),
                    LegalParagraph.Bullet("Specify accurate pickup zone information and availability windows"),
                    LegalParagraph.Bullet("Disclose known damage or important limitations"),
                    LegalParagraph.Bullet("Keep listing availability up to date"),
                    LegalParagraph.Body("Listing or lending an item does not transfer ownership to another user.")
                )
            ),
            LegalSection(
                heading = "4. Borrowing Responsibilities",
                paragraphs = listOf(
                    LegalParagraph.Body("When requesting an item, the borrower agrees to:"),
                    LegalParagraph.Bullet("Review the item details, pickup spot, pricing/deposit, and duration limit before submitting a request"),
                    LegalParagraph.Bullet("Commit to returning the item within the agreed borrowing duration selected in the request"),
                    LegalParagraph.Bullet("Use reasonable care while handling the borrowed item"),
                    LegalParagraph.Bullet("Communicate with the owner promptly if a delay or problem arises"),
                    LegalParagraph.Bullet("Return the item in substantially the same condition, allowing for reasonable wear from normal use"),
                    LegalParagraph.Body(
                        "Borrowers must not misuse, intentionally damage, sell, transfer, or lend borrowed items to another person without the owner's permission."
                    )
                )
            ),
            LegalSection(
                heading = "5. Borrowing Duration, Return Deadlines & Overdue Status",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "When submitting a request, the borrower selects an agreed borrowing duration within the listing's permitted policy. Once the item owner confirms physical handover, the server-recorded handover timestamp plus the agreed borrowing duration determines the return deadline."
                    ),
                    LegalParagraph.Body(
                        "Borrowers are responsible for returning items by that calculated deadline. If a borrower cannot return an item on time, they should notify the owner early and arrange return as soon as possible."
                    ),
                    LegalParagraph.Body(
                        "An overdue display status indicates that the calculated deadline passed while the exchange remained actively borrowed without the borrower initiating a return or the owner confirming completion. An overdue status does not, by itself, establish theft, fraud, or intentional misconduct."
                    )
                )
            ),
            LegalSection(
                heading = "6. Damage, Loss, or Non-Return",
                paragraphs = listOf(
                    LegalParagraph.Body("Borrowers must inform the owner promptly if an item is:"),
                    LegalParagraph.Bullet("Lost or misplaced"),
                    LegalParagraph.Bullet("Accidentally or intentionally damaged"),
                    LegalParagraph.Bullet("Unavailable for return by the agreed deadline"),
                    LegalParagraph.Bullet("Affected by circumstances preventing normal return"),
                    LegalParagraph.Body(
                        "Users should attempt to resolve disagreements honestly and respectfully. Where an item is not returned, lost, or damaged, the affected user may retain their recorded exchange history and seek appropriate assistance through institutional or lawful channels."
                    ),
                    LegalParagraph.Body(
                        "BorrowBuddy does not provide in-app dispute mediation and does not guarantee item recovery, compensation, or a particular dispute outcome."
                    )
                )
            ),
            LegalSection(
                heading = "7. Exchange Records & Future Accountability Confirmations",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "BorrowBuddy records core exchange details—including borrower and owner identifiers, item and duration terms, server-authoritative lifecycle timestamps, status changes, and handover/return records—to maintain transparency and exchange history."
                    ),
                    LegalParagraph.Body(
                        "BorrowBuddy may also introduce explicit in-app acknowledgement steps requiring users to confirm general terms or specific borrowing commitments before submitting a request. Any electronic acknowledgement recorded in the app serves as an application activity record and should not be represented as a certified digital signature or a guarantee of legal enforceability."
                    )
                )
            ),
            LegalSection(
                heading = "8. Physical Handover and Return Verification",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "BorrowBuddy provides QR-code and 4-digit PIN verification to help owners and borrowers confirm physical item handover, and separate in-app return initiation and owner return confirmation steps when the item is brought back."
                    ),
                    LegalParagraph.Body(
                        "Users should inspect the item's identity and condition in person before confirming handover or return. Recording a handover or return in the application does not replace physical inspection, and users must not falsely confirm handover or return."
                    )
                )
            ),
            LegalSection(
                heading = "9. Prohibited Activities",
                paragraphs = listOf(
                    LegalParagraph.Body("Users must not:"),
                    LegalParagraph.Bullet("Create fake or misleading accounts or impersonate another student"),
                    LegalParagraph.Bullet("Post items they do not have permission to lend"),
                    LegalParagraph.Bullet("Submit fraudulent borrowing requests"),
                    LegalParagraph.Bullet("Falsely confirm physical handover or return"),
                    LegalParagraph.Bullet("Misuse another user's personal information"),
                    LegalParagraph.Bullet("Harass, threaten, or intimidate other users"),
                    LegalParagraph.Bullet("Attempt to manipulate Firestore records, timestamps, or bypass access controls"),
                    LegalParagraph.Bullet("Use BorrowBuddy for unlawful or harmful activities")
                )
            ),
            LegalSection(
                heading = "10. Platform Capabilities & Enforcement Limitations",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "Automated moderation, automated account suspension, persisted user-report queues, and enforced user-blocking workflows are not currently implemented inside the mobile application."
                    ),
                    LegalParagraph.Body(
                        "Where credible evidence of misuse or policy violation is reported through support channels, administrators may review available records and take manual service-level action where technically feasible."
                    )
                )
            ),
            LegalSection(
                heading = "11. Application Limitations",
                paragraphs = listOf(
                    LegalParagraph.Body("BorrowBuddy provides a coordination tool for student-to-student lending and:"),
                    LegalParagraph.Bullet("Does not own items listed by users or verify physical item condition"),
                    LegalParagraph.Bullet("Does not verify user enrollment or guarantee the accuracy of every listing"),
                    LegalParagraph.Bullet("Does not physically supervise exchanges or hold deposits"),
                    LegalParagraph.Bullet("Does not guarantee that a borrower will return an item or prevent damage/loss"),
                    LegalParagraph.Bullet("Does not replace campus disciplinary procedures or applicable legal remedies"),
                    LegalParagraph.Body("Users remain responsible for their own lending and borrowing decisions.")
                )
            ),
            LegalSection(
                heading = "12. Privacy",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "The collection and handling of personal information are explained in the BorrowBuddy Privacy Policy. These Terms & Conditions should be read together with that policy."
                    )
                )
            ),
            LegalSection(
                heading = "13. Changes to These Terms",
                paragraphs = listOf(
                    LegalParagraph.Body(
                        "BorrowBuddy may update these Terms when application functionality or requirements change. The currently applicable version and effective date are displayed inside the application."
                    )
                )
            ),
            LegalSection(
                heading = "14. Contact",
                paragraphs = listOf(
                    LegalParagraph.Body("For questions or concerns regarding these Terms, contact BorrowBuddy Support at:"),
                    LegalParagraph.Body(SUPPORT_EMAIL)
                )
            )
        ),
        footerNote = "By using BorrowBuddy, you agree to follow these Terms & Conditions v$CURRENT_POLICY_VERSION.",
        supportEmail = SUPPORT_EMAIL
    )
}
