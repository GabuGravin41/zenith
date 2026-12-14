package com.zenith.domain.parser

import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class SmsParserTest {

    @Test
    fun parsesRealMpesaDatesAccurately() {
        val samples = listOf(
            "UIJHU6QWJY Confirmed. Ksh40.00 sent to CHRISPINE  OKOTH on 19/9/26 at 5:33 PM. New M-PESA balance is Ksh3,409.10. Transaction cost, Ksh0.00." to Triple(2026, Calendar.SEPTEMBER, 19),
            "TIA7BVKNMP Confirmed. Ksh20.00 sent to Safaricom Offers for account Tunukiwa on 10/9/25 at 8:09 PM. New M-PESA balance is Ksh2,448.00. Transaction cost, Ksh0.00." to Triple(2025, Calendar.SEPTEMBER, 10),
            "TG863HQ0W8 Confirmed. Ksh20.00 paid to Kelvin Nambikhwa Jomo. on 8/7/25 at 10:58 AM.New M-PESA balance is Ksh4,814.00. Transaction cost, Ksh0.00." to Triple(2025, Calendar.JULY, 8),
            "UD8HUBRV51 Confirmed. Ksh23.00 paid to TINGG. on 8/4/26 at 7:46 AM.New M-PESA balance is Ksh572.00. Transaction cost, Ksh0.00." to Triple(2026, Calendar.APRIL, 8),
            "TFH1BIGQ8H Confirmed. Ksh20.00 sent to SAFARICOM DATA BUNDLES for account SAFARICOM DATA BUNDLES on 17/6/25 at 10:25 PM. New M-PESA balance is Ksh6,688.00. Transaction cost, Ksh0.00." to Triple(2025, Calendar.JUNE, 17)
        )

        for ((sms, expected) in samples) {
            val tx = SmsParser.parseSingleSms(sms, "MPESA", null)
            assertNotNull("Should parse: $sms", tx)
            val cal = Calendar.getInstance().apply { time = tx!!.date }
            assertEquals("Year mismatch for $sms", expected.first, cal.get(Calendar.YEAR))
            assertEquals("Month mismatch for $sms", expected.second, cal.get(Calendar.MONTH))
            assertEquals("Day mismatch for $sms", expected.third, cal.get(Calendar.DAY_OF_MONTH))
        }
    }

    @Test
    fun concurrentParsingNeverCorruptsDates() {
        val sms1 = "UIJHU6QWJY Confirmed. Ksh40.00 sent to CHRISPINE  OKOTH on 19/9/26 at 5:33 PM. New M-PESA balance is Ksh3,409.10."
        val sms2 = "TIA7BVKNMP Confirmed. Ksh20.00 sent to Safaricom Offers for account Tunukiwa on 10/9/25 at 8:09 PM. New M-PESA balance is Ksh2,448.00."

        val pool = Executors.newFixedThreadPool(8)
        val tasks = (1..400).map { i ->
            Callable {
                val sms = if (i % 2 == 0) sms1 else sms2
                val expectedYear = if (i % 2 == 0) 2026 else 2025
                val tx = SmsParser.parseSingleSms(sms, "MPESA", null)!!
                val cal = Calendar.getInstance().apply { time = tx.date }
                assertEquals("Thread corruption detected! Got year ${cal.get(Calendar.YEAR)}", expectedYear, cal.get(Calendar.YEAR))
            }
        }
        val futures = pool.invokeAll(tasks)
        futures.forEach { it.get() }
        pool.shutdown()
    }

    @Test
    fun deterministicIdWithoutReference() {
        val sms = "Dear Customer, your Stanbic account was debited with KES 500.00 on 2026-05-10."
        val tx1 = SmsParser.parseSingleSms(sms, "STANBIC", 1778371200000L)!!
        val tx2 = SmsParser.parseSingleSms(sms, "STANBIC", 1778371200000L)!!
        assertEquals("IDs must be deterministic across rescans", tx1.id, tx2.id)
    }

    @Test
    fun cleansPartyNamesOfPhonesAndExtraSpaces() {
        val sms = "UK9MU1WW5V Confirmed.You have received Ksh55.00 from Anis  Ali 0705***296 on 9/11/26 at 3:56 PM New M-PESA balance is Ksh1,113.77."
        val tx = SmsParser.parseSingleSms(sms, "MPESA", null)!!
        assertEquals("Anis Ali", tx.partyName)
        assertEquals(1113.77, tx.balance!!, 0.01)
    }

    @Test
    fun parsesImBankDebitCreditAndMpesaTransfer() {
        val debitSms = "Dear Customer, your I&M Bank account 0123***456 has been debited with KES 4,500.00 to M-PESA on 12/10/2026. Available balance is KES 28,450.00. Ref: IM998877"
        val debitTx = SmsParser.parseSingleSms(debitSms, "I&M Bank", null)
        assertNotNull("I&M Bank debit mentioning M-PESA should parse as IM_BANK", debitTx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, debitTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, debitTx.type)
        assertEquals(4500.0, debitTx.amount, 0.01)
        assertEquals(28450.0, debitTx.balance!!, 0.01)
        assertEquals("IM998877", debitTx.reference)

        val creditSms = "Dear Customer, your I&M Bank account has been credited with KES 50,000.00 from ACME CORP on 01/11/2026. Available balance is KES 78,450.00."
        val creditTx = SmsParser.parseSingleSms(creditSms, "IMBANK", null)
        assertNotNull(creditTx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, creditTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.CREDIT, creditTx.type)
        assertEquals(50000.0, creditTx.amount, 0.01)

        val otpSms = "Your I&M Bank OTP is 482910. Valid for 5 minutes."
        assertNull("OTP must not parse as transaction", SmsParser.parseSingleSms(otpSms, "I&M Bank", null))
    }

    @Test
    fun partyLedgerSeparatesOwnBanksAndTracksFees() {
        val txs = listOf(
            com.zenith.data.local.TransactionEntity(
                id = "1", date = 1700000000000L, amount = 5000.0, type = "DEBIT",
                description = "Sent to Equity Bank", category = "TRANSFER", source = "MPESA",
                rawText = "", fee = 33.0, partyName = "Equity Bank"
            ),
            com.zenith.data.local.TransactionEntity(
                id = "2", date = 1700001000000L, amount = 2000.0, type = "CREDIT",
                description = "Received from Equity Bank", category = "TRANSFER", source = "MPESA",
                rawText = "", fee = 0.0, partyName = "Equity Bank"
            ),
            com.zenith.data.local.TransactionEntity(
                id = "3", date = 1700002000000L, amount = 1500.0, type = "CREDIT",
                description = "Received from Nikki Nyouncho", category = "TRANSFER", source = "MPESA",
                rawText = "", fee = 0.0, partyName = "Nikki Nyouncho"
            ),
            com.zenith.data.local.TransactionEntity(
                id = "4", date = 1700003000000L, amount = 4000.0, type = "DEBIT",
                description = "Sent to NIKKI NYOUNCHO", category = "TRANSFER", source = "MPESA",
                rawText = "", fee = 57.0, partyName = "NIKKI NYOUNCHO"
            )
        )

        val ledgers = com.zenith.domain.PartyLedgerEngine.buildLedgers(txs, emptyList())
        val equity = ledgers.find { it.name.contains("Equity", ignoreCase = true) }!!
        val nikki = ledgers.find { it.name.contains("Nikki", ignoreCase = true) }!!

        assertTrue("Equity should auto-detect as self bank", equity.isSelfAccount)
        assertEquals(3000.0, equity.net, 0.01)
        assertEquals(33.0, equity.totalFees, 0.01)

        assertFalse("Nikki should be a person, not a bank", nikki.isSelfAccount)
        assertEquals(2500.0, nikki.net, 0.01)
        assertEquals(1500.0, nikki.received, 0.01)
        assertEquals(4000.0, nikki.sent, 0.01)
        assertEquals(57.0, nikki.totalFees, 0.01)
    }

    @Test
    fun parsesAdditionalBankSmsFormats() {
        val dtbSms = "DTB: Your account has been debited with KES 2,350.00 to M-PESA on 14/12/2026. Available balance KES 18,000.00. Ref: DTB123456"
        val dtbTx = SmsParser.parseSingleSms(dtbSms, "DTB", null)
        assertNotNull(dtbTx)
        assertEquals(com.zenith.domain.model.TransactionSource.DTB, dtbTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, dtbTx.type)
        assertEquals(2350.0, dtbTx.amount, 0.01)
        assertEquals("M-PESA", dtbTx.partyName)

        val familySms = "Family Bank: You have received KES 12,000.00 from JOHN DOE on 13/12/2026. Balance is KES 25,000.00. Transaction Id: FB998811"
        val familyTx = SmsParser.parseSingleSms(familySms, "FamilyBank", null)
        assertNotNull(familyTx)
        assertEquals(com.zenith.domain.model.TransactionSource.FAMILY_BANK, familyTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.CREDIT, familyTx.type)
        assertEquals(12000.0, familyTx.amount, 0.01)
        assertEquals("JOHN DOE", familyTx.partyName)
    }

    @Test
    fun parsesImBankAlternateFormats() {
        val posSms = "I&M Bank: Account 0123***456 has been DR KES 2,450.00 at JAVA HOUSE on 14/12/2026. Available balance KES 12,550.00. Ref: IMDR123"
        val posTx = SmsParser.parseSingleSms(posSms, "IMBANK", null)
        assertNotNull(posTx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, posTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, posTx.type)
        assertEquals(2450.0, posTx.amount, 0.01)

        val reversalSms = "I&M Bank: A reversal of KES 850.00 has been credited to your account on 13/12/2026. Balance KES 13,400.00. Tran Id: IMCR456"
        val reversalTx = SmsParser.parseSingleSms(reversalSms, "I&M Bank", null)
        assertNotNull(reversalTx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, reversalTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.CREDIT, reversalTx.type)
        assertEquals(850.0, reversalTx.amount, 0.01)
    }

    @Test
    fun parsesOtgAsImBank() {
        val sms = "Account 0123***456 was debited KES 1,275.00 for POS purchase at NAIVAS on 14/12/2026. Available balance is KES 9,725.00. Ref IM765432"
        val tx = SmsParser.parseSingleSms(sms, "OTG", null)
        assertNotNull(tx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, tx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, tx.type)
        assertEquals(1275.0, tx.amount, 0.01)
        assertEquals(9725.0, tx.balance!!, 0.01)
    }

    @Test
    fun parsesRealEquityDeposits() {
        val sms = "Dear DALTON OMONDI OPONDO, Your transaction of KES. 4,000.00 has successfully been deposited to Equity Account in favor of DALTON OMONDI OPONDO Ref. Number UL5HU4HFHV on 05-12-2026 at 17:08. Thank you."
        val tx = SmsParser.parseSingleSms(sms, "Equity Bank", null)
        assertNotNull(tx)
        assertEquals(com.zenith.domain.model.TransactionSource.EQUITY, tx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.CREDIT, tx.type)
        assertEquals(4000.0, tx.amount, 0.01)
        assertEquals("UL5HU4HFHV", tx.reference)
        assertEquals("DALTON OMONDI OPONDO", tx.partyName)
    }

    @Test
    fun parsesIandmBankSenderAndGenericCredit() {
        val sms = "Your account was credited KES 3,000.00 on 14/12/2026. Available balance is KES 15,000.00. Ref: IM123456"
        val tx = SmsParser.parseSingleSms(sms, "IANDMBANK", null)
        assertNotNull(tx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, tx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.CREDIT, tx.type)
        assertEquals(3000.0, tx.amount, 0.01)
        assertEquals(15000.0, tx.balance!!, 0.01)
    }

    @Test
    fun parsesDearCustomerSmsWithoutBankName() {
        val debitSms = "Dear Customer, account 0123***456 has been debited KES 1,750.00 via POS on 14/12/2026. Available balance is KES 8,250.00. Reference: BK765432"
        val debitTx = SmsParser.parseSingleSms(debitSms, "UNKNOWN123", null)
        assertNotNull(debitTx)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, debitTx!!.type)
        assertEquals(1750.0, debitTx.amount, 0.01)
        assertEquals(8250.0, debitTx.balance!!, 0.01)

        val otpSms = "Dear Customer, your OTP is 123456. It expires in 5 minutes."
        assertNull(SmsParser.parseSingleSms(otpSms, "UNKNOWN123", null))
    }

    @Test
    fun mpesaAndEquityWithSameReferenceDoNotCollide() {
        val mpesaSms = "UL5HU4HFHV Confirmed. Ksh4,000.00 sent to Equity Bank for account 0123456 on 5/12/26 at 5:08 PM. New M-PESA balance is Ksh1,200.00. Transaction cost, Ksh33.00."
        val equitySms = "Dear DALTON OMONDI OPONDO, Your transaction of KES. 4,000.00 has successfully been deposited to Equity Account in favor of DALTON OMONDI OPONDO Ref. Number UL5HU4HFHV on 05-12-2026 at 17:08. Thank you."

        val mpesaTx = SmsParser.parseSingleSms(mpesaSms, "MPESA", null)!!
        val equityTx = SmsParser.parseSingleSms(equitySms, "Equity Bank", null)!!

        assertNotEquals(
            "M-Pesa and Equity sharing ref UL5HU4HFHV must have distinct IDs so SQLite does not drop the bank SMS",
            mpesaTx.id,
            equityTx.id
        )
        assertEquals(com.zenith.domain.model.TransactionSource.MPESA, mpesaTx.source)
        assertEquals(com.zenith.domain.model.TransactionSource.EQUITY, equityTx.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, mpesaTx.type)
        assertEquals(com.zenith.domain.model.TransactionType.CREDIT, equityTx.type)
    }

    @Test
    fun dearCustomerBankSmsWithoutBankNameInBodyAndCreditViaTransfer() {
        val imCreditViaTransfer = "Dear Customer, your account 010***789 has been credited with KES. 15,000.00 via PesaLink transfer from ACME LTD on 10/12/2026. Available balance: KES. 42,300.50."
        val creditTx = SmsParser.parseSingleSms(imCreditViaTransfer, "I&M Bank", null)
        assertNotNull(creditTx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, creditTx!!.source)
        assertEquals("Credited via transfer must be CREDIT, not DEBIT", com.zenith.domain.model.TransactionType.CREDIT, creditTx.type)
        assertEquals(15000.0, creditTx.amount, 0.01)
        assertEquals(42300.50, creditTx.balance!!, 0.01)

        val imCardSms = "Dear Customer, your card ending 4321 was used for KES. 1,250.00 at NAIVAS SUPERMARKET on 11/12/2026. Dial *458# to check balance."
        val cardTx = SmsParser.parseSingleSms(imCardSms, "I&M", null)
        assertNotNull(cardTx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, cardTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, cardTx.type)
        assertEquals(1250.0, cardTx.amount, 0.01)
        assertNull("Must not grab USSD *458# as account balance", cardTx.balance)

        val equitySent = "Dear Customer, you have sent KES. 3,500.00 to JANE DOE on 12/12/2026. Check balance on *247#."
        val sentTx = SmsParser.parseSingleSms(equitySent, "Equity Bank", null)
        assertNotNull(sentTx)
        assertEquals(com.zenith.domain.model.TransactionSource.EQUITY, sentTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, sentTx.type)
        assertEquals(3500.0, sentTx.amount, 0.01)
        assertNull("Must not grab USSD *247# as account balance", sentTx.balance)
    }

    @Test
    fun partyRelationshipTagsAndCashAdjustmentWork() {
        val txs = listOf(
            com.zenith.data.local.TransactionEntity(
                id = "s1", date = 1700000000000L, amount = 80000.0, type = "CREDIT",
                description = "Received from ACME EMPLOYER", category = "OTHER", source = "IM_BANK",
                rawText = "", partyName = "ACME EMPLOYER"
            ),
            com.zenith.data.local.TransactionEntity(
                id = "c1", date = 1700001000000L, amount = 5000.0, type = "CREDIT",
                description = "Received from JOHN FRIEND", category = "TRANSFER", source = "MPESA",
                rawText = "", partyName = "JOHN FRIEND"
            )
        )
        val overrides = listOf(
            com.zenith.data.local.PartyOverrideEntity(
                partyName = "Acme Employer",
                relationshipTag = com.zenith.domain.PartyRelationshipTag.SALARY.name
            ),
            com.zenith.data.local.PartyOverrideEntity(
                partyName = "John Friend",
                relationshipTag = com.zenith.domain.PartyRelationshipTag.DEBT.name,
                cashAdjustment = 5000.0 // User lent John 5,000 in cash earlier
            )
        )

        val ledgers = com.zenith.domain.PartyLedgerEngine.buildLedgers(txs, overrides)
        val employer = ledgers.find { it.name.equals("Acme Employer", ignoreCase = true) }!!
        val friend = ledgers.find { it.name.equals("John Friend", ignoreCase = true) }!!

        assertEquals(com.zenith.domain.PartyRelationshipTag.SALARY, employer.relationshipTag)
        assertEquals(80000.0, employer.received, 0.01)

        // Friend sent 5,000 M-Pesa, offset by 5,000 cash given earlier -> net 0.0!
        assertEquals(0.0, friend.net, 0.01)
    }

    @Test
    fun linearRegressionForecastComputesAccurateTrendAndExcludesSelfBanks() {
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_MONTH, 15)
        // Build 6 completed months with a clean linear trend: 10k, 12k, 14k, 16k, 18k, 20k (+2k/month)
        val txs = mutableListOf<com.zenith.data.local.TransactionEntity>()
        for (i in 0 until 6) {
            val c = (cal.clone() as Calendar).apply { add(Calendar.MONTH, -(6 - i)) }
            txs.add(
                com.zenith.data.local.TransactionEntity(
                    id = "m-$i",
                    date = c.timeInMillis,
                    amount = 10000.0 + i * 2000.0,
                    type = "DEBIT",
                    description = "Paid to Naivas",
                    category = "SHOPPING",
                    source = "MPESA",
                    rawText = "",
                    partyName = "Naivas"
                )
            )
            // Add a huge self-bank transfer that MUST be excluded from spending projection
            txs.add(
                com.zenith.data.local.TransactionEntity(
                    id = "self-$i",
                    date = c.timeInMillis,
                    amount = 100000.0,
                    type = "DEBIT",
                    description = "Sent to Equity Bank",
                    category = "TRANSFER",
                    source = "MPESA",
                    rawText = "",
                    partyName = "Equity Bank"
                )
            )
        }

        val forecast = com.zenith.domain.ForecastEngine.computeForecast(
            transactions = txs,
            overrides = emptyList(),
            lookbackMonths = 12,
            horizonMonths = 6
        )

        assertTrue("Expected positive spending slope (~+2000/mo), got ${forecast.expenseSlopePerMonth}", forecast.expenseSlopePerMonth > 1000.0)
        assertTrue("Self-bank transfers should be excluded from avgMonthlyExpense, got ${forecast.avgMonthlyExpense}", forecast.avgMonthlyExpense < 30000.0)
        assertEquals(6, forecast.projectedPoints.size)
    }

    @Test
    fun parsesVerbatimImBankEquityAndBlocksSafaricomPromoSpam() {
        // 1. Real I&M Bank -> M-Pesa transfer to Nicky Mokaya Nyauncho
        val imTransfer = "Bank to M-PESA transfer of KES 16,100.00 to 0711665779 - Nicky Mokaya Nyauncho successfully processed. Transaction Ref ID: 6139WVQG9217. M-PESA Ref ID: ULC7V6FM66."
        val imTx = SmsParser.parseSingleSms(imTransfer, "IANDMBANK", null)
        assertNotNull(imTx)
        assertEquals(com.zenith.domain.model.TransactionSource.IM_BANK, imTx!!.source)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, imTx.type)
        assertEquals(16100.0, imTx.amount, 0.01)
        assertEquals("Nicky Mokaya Nyauncho", imTx.partyName)
        assertEquals("6139WVQG9217", imTx.reference)

        // 2. Real I&M Bank paid to with (Acc ...)
        val imPaid = "KES 80.00 paid to SAMUEL NGIGI MWANGI (Acc 11131) on 14/02/26 at 08:08 PM Ref: UBEHU6KJBO. Enquiries, call 0719088000."
        val imPaidTx = SmsParser.parseSingleSms(imPaid, "IANDMBANK", null)!!
        assertEquals("SAMUEL NGIGI MWANGI", imPaidTx.partyName)
        assertEquals(com.zenith.domain.model.TransactionType.DEBIT, imPaidTx.type)

        // 3. Real I&M Bank received from "... - KES ACC"
        val imRecv = "You have received KES 1,000.00 from IAN MUHUHU CHEGE - KES ACC. Transaction Ref ID: 3497XKMM9631. Mpesa Ref ID: UB9HU648."
        val imRecvTx = SmsParser.parseSingleSms(imRecv, "IANDMBANK", null)!!
        assertEquals(com.zenith.domain.model.TransactionType.CREDIT, imRecvTx.type)
        assertEquals("IAN MUHUHU CHEGE", imRecvTx.partyName)

        // 4. Real Equity Bank outgoing "has been credited to <phone> <Name>" MUST be DEBIT!
        val eqOut = "Your transaction of Kshs. 5000.0  has been credited to  0711665779  Nicky Mokaya Nyauncho. Ref.  EQAA90EB6267A62. MPESA"
        val eqOutTx = SmsParser.parseSingleSms(eqOut, "Equity Bank", null)!!
        assertEquals(com.zenith.domain.model.TransactionSource.EQUITY, eqOutTx.source)
        assertEquals("Equity 'credited to <person>' must be DEBIT", com.zenith.domain.model.TransactionType.DEBIT, eqOutTx.type)
        assertEquals(5000.0, eqOutTx.amount, 0.01)
        assertEquals("Nicky Mokaya Nyauncho", eqOutTx.partyName)

        // 5. Promo spam must be ignored completely
        val promo1 = "Pata More na M-PESA Business Till! Good news! ALL Transactions up to Ksh 500 are NOW FREE, making it now more affordable"
        val promo2 = "Stay connected with our love! You have received Sh20=45 Mins valid 3hrs. Keep talking, keep connecting."
        val promo3 = "You have received S-HOOK Night bundle 5120.0 MB @Sh50. The bundle will be available for use from 12am to 6am"
        assertNull(SmsParser.parseSingleSms(promo1, "SAFARICOM", null))
        assertNull(SmsParser.parseSingleSms(promo2, "SAF_OfaMOTO", null))
        assertNull(SmsParser.parseSingleSms(promo3, "Safaricom", null))

        // 6. Merchant tills must NOT be auto-tagged as "My Own Bank"
        assertFalse(com.zenith.domain.PartyLedgerEngine.isLikelySelfBank("Lipa Na Kcb"))
        assertFalse(com.zenith.domain.PartyLedgerEngine.isLikelySelfBank("Boresha Sacco"))
        assertFalse(com.zenith.domain.PartyLedgerEngine.isLikelySelfBank("Cooperative Collection"))
        assertTrue(com.zenith.domain.PartyLedgerEngine.isLikelySelfBank("Equity Paybill"))
    }

    @Test
    fun evaluatesRepaymentPlanProgressAccuratelyFromAgreementDate() {
        val agreementStart = 1796083200000L // Dec 1, 2026
        val beforeAgreement = agreementStart - 10L * 24 * 60 * 60 * 1000L
        val afterAgreement1 = agreementStart + 4L * 24 * 60 * 60 * 1000L
        val afterAgreement2 = agreementStart + 10L * 24 * 60 * 60 * 1000L

        val plan = com.zenith.data.local.RepaymentPlanEntity(
            partyName = "Nicky Mokaya Nyauncho",
            direction = "OWES_ME",
            agreedAmount = 95000.0,
            agreementDate = agreementStart,
            manualPaidAmount = 5000.0,
            frequency = "Monthly",
            notes = "Lost 80k initial capital; agreed to repay 95k"
        )

        val txs = listOf(
            // Old payment BEFORE the agreement date -> must NOT count toward the 95k repayment
            com.zenith.data.local.TransactionEntity(
                id = "old", date = beforeAgreement, amount = 12000.0, type = "CREDIT",
                description = "Received from Nicky Mokaya Nyauncho", category = "TRANSFER",
                source = "MPESA", rawText = "", partyName = "Nicky Mokaya Nyauncho"
            ),
            // Two repayments AFTER agreement date -> 10k + 15k = 25k via SMS
            com.zenith.data.local.TransactionEntity(
                id = "r1", date = afterAgreement1, amount = 10000.0, type = "CREDIT",
                description = "Received from Nicky Mokaya Nyauncho", category = "TRANSFER",
                source = "MPESA", rawText = "", partyName = "Nicky Mokaya Nyauncho"
            ),
            com.zenith.data.local.TransactionEntity(
                id = "r2", date = afterAgreement2, amount = 15000.0, type = "CREDIT",
                description = "Received from Nicky Mokaya Nyauncho", category = "TRANSFER",
                source = "MPESA", rawText = "", partyName = "Nicky Mokaya Nyauncho"
            )
        )

        val progress = com.zenith.domain.PartyLedgerEngine.evaluateRepaymentPlan(plan, txs)
        assertEquals(25000.0, progress.smsPaidSinceAgreement, 0.01)
        assertEquals(2, progress.smsPaymentCount)
        assertEquals(30000.0, progress.totalPaid, 0.01) // 25k SMS + 5k manual cash
        assertEquals(65000.0, progress.remaining, 0.01) // 95k - 30k = 65k left
    }
}
