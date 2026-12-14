package com.zenith.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.zenith.data.local.RepaymentPlanEntity
import com.zenith.domain.PartyLedgerEngine
import com.zenith.ui.MainViewModel
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

/**
 * Full-screen Repayment Agreement & Evidence Vault for any party in Party Ledger.
 * - Set agreed total amount (e.g. KES 95,000), agreement start date, optional due date,
 *   payment schedule, installment size, manual cash repayments, and agreement terms/notes.
 * - Optional Evidence Vault: snap a photo with the camera OR attach existing photos/PDFs/docs.
 *   All files are copied locally into app-private filesDir/evidence/ so they never expire.
 * - Live progress automatically tracks SMS repayments received/sent since the agreement start date!
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepaymentPlanScreen(
    partyName: String,
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val transactions by viewModel.transactions.collectAsState()
    val partyOverrides by viewModel.partyOverrides.collectAsState()
    val repaymentPlans by viewModel.repaymentPlans.collectAsState()
    val isPrivacyMode by viewModel.isPrivacyModeEnabled.collectAsState()

    val existingPlan = remember(repaymentPlans, partyName) {
        repaymentPlans.find { it.partyName.equals(partyName, ignoreCase = true) }
    }
    val partyEntry = remember(transactions, partyOverrides, partyName) {
        PartyLedgerEngine.buildLedgers(transactions, partyOverrides)
            .find { it.name.equals(partyName, ignoreCase = true) }
    }
    val canonicalName = existingPlan?.partyName ?: partyEntry?.name ?: partyName

    // Editable form state
    var direction by remember(existingPlan) {
        mutableStateOf(
            existingPlan?.direction ?: if ((partyEntry?.net ?: 0.0) < 0) "I_OWE" else "OWES_ME"
        )
    }
    var agreedAmountText by remember(existingPlan) {
        mutableStateOf(
            existingPlan?.agreedAmount?.let { if (it > 0) String.format(Locale.US, "%.0f", it) else "" } ?: ""
        )
    }
    var manualPaidText by remember(existingPlan) {
        mutableStateOf(
            existingPlan?.manualPaidAmount?.let { if (it > 0) String.format(Locale.US, "%.0f", it) else "" } ?: ""
        )
    }
    var installmentText by remember(existingPlan) {
        mutableStateOf(
            existingPlan?.installmentAmount?.let { if (it > 0) String.format(Locale.US, "%.0f", it) else "" } ?: ""
        )
    }
    var frequency by remember(existingPlan) { mutableStateOf(existingPlan?.frequency ?: "Flexible") }
    var agreementDate by remember(existingPlan) {
        mutableStateOf(existingPlan?.agreementDate ?: System.currentTimeMillis())
    }
    var dueDate by remember(existingPlan) { mutableStateOf(existingPlan?.dueDate) }
    var notes by remember(existingPlan) { mutableStateOf(existingPlan?.notes ?: "") }
    var evidenceList by remember(existingPlan) {
        mutableStateOf(existingPlan?.evidenceList() ?: emptyList())
    }

    var datePickerTarget by remember { mutableStateOf<String?>(null) } // "AGREEMENT" | "DUE"
    var previewImagePath by remember { mutableStateOf<String?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()) }
    val frequencies = listOf("Flexible", "Weekly", "Bi-weekly", "Monthly", "One-time")

    // Camera photo capture -> saves straight into app-private filesDir/evidence/
    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingCameraFile
        if (success && file != null && file.exists() && file.length() > 0L) {
            evidenceList = evidenceList + file.absolutePath
        } else {
            file?.delete()
        }
        pendingCameraFile = null
    }

    // Document / Photo picker -> copies selected file safely into filesDir/evidence/
    val pickDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val copied = copyUriToEvidenceDir(context, uri)
            if (copied != null) {
                evidenceList = evidenceList + copied.absolutePath
            }
        }
    }

    // Live preview calculation
    val draftPlan = RepaymentPlanEntity(
        partyName = canonicalName,
        direction = direction,
        agreedAmount = agreedAmountText.toDoubleOrNull() ?: 0.0,
        agreementDate = agreementDate,
        manualPaidAmount = manualPaidText.toDoubleOrNull() ?: 0.0,
        installmentAmount = installmentText.toDoubleOrNull(),
        frequency = frequency,
        dueDate = dueDate,
        notes = notes.trim(),
        evidencePaths = evidenceList.joinToString("|")
    )
    val liveProgress = remember(draftPlan, partyEntry) {
        PartyLedgerEngine.evaluateRepaymentPlan(
            plan = draftPlan,
            partyTransactions = partyEntry?.transactions ?: emptyList()
        )
    }

    fun fmt(v: Double) = if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", v)}"

    // ── Date Picker Dialog ──
    if (datePickerTarget != null) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = if (datePickerTarget == "AGREEMENT") agreementDate else (dueDate ?: System.currentTimeMillis())
        )
        DatePickerDialog(
            onDismissRequest = { datePickerTarget = null },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        if (datePickerTarget == "AGREEMENT") agreementDate = millis
                        else dueDate = millis
                    }
                    datePickerTarget = null
                }) { Text("Apply") }
            },
            dismissButton = {
                TextButton(onClick = { datePickerTarget = null }) { Text("Cancel") }
            }
        ) { DatePicker(state = pickerState) }
    }

    // ── Full-screen Image Evidence Preview ──
    previewImagePath?.let { imgPath ->
        Dialog(
            onDismissRequest = { previewImagePath = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable { previewImagePath = null },
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = File(imgPath),
                    contentDescription = "Evidence photo",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
                IconButton(
                    onClick = { previewImagePath = null },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp)
                        .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Remove Agreement?", fontWeight = FontWeight.Bold) },
            text = { Text("This removes the repayment agreement and its notes for $canonicalName. Your SMS transactions are never deleted.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteRepaymentPlan(canonicalName)
                        showDeleteConfirm = false
                        onNavigateBack()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Repayment Agreement", fontWeight = FontWeight.Bold)
                        Text(canonicalName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (existingPlan != null) {
                        IconButton(onClick = { showDeleteConfirm = true }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete Plan", tint = Color(0xFFEF4444))
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ── Live Progress Preview Banner ──
            if (draftPlan.agreedAmount > 0.0) {
                val isComplete = liveProgress.remaining <= 0.0
                val gradient = if (isComplete) {
                    listOf(Color(0xFF065F46), Color(0xFF059669))
                } else if (direction == "OWES_ME") {
                    listOf(Color(0xFF1E3A8A), Color(0xFF0F172A))
                } else {
                    listOf(Color(0xFF7F1D1D), Color(0xFF450A0A))
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Brush.linearGradient(gradient))
                            .padding(18.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (isComplete) "Fully Paid Off"
                                    else if (direction == "OWES_ME") "Remaining Owed To You"
                                    else "Remaining You Owe",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White.copy(alpha = 0.8f)
                                )
                                Text(
                                    "${(liveProgress.progressRatio * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFF4ADE80)
                                )
                            }

                            Text(
                                fmt(liveProgress.remaining),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )

                            LinearProgressIndicator(
                                progress = { liveProgress.progressRatio },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = Color(0xFF4ADE80),
                                trackColor = Color.White.copy(alpha = 0.2f)
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text("Agreed Total", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f))
                                    Text(fmt(draftPlan.agreedAmount), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("SMS Paid (${liveProgress.smsPaymentCount})", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f))
                                    Text(fmt(liveProgress.smsPaidSinceAgreement), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Color(0xFF4ADE80))
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text("Cash Paid", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f))
                                    Text(fmt(liveProgress.manualPaid), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Color(0xFF67E8F9))
                                }
                            }

                            liveProgress.daysUntilDue?.let { days ->
                                Text(
                                    when {
                                        isComplete -> "Agreement settled!"
                                        days < 0 -> "Overdue by ${-days} day(s)"
                                        days == 0L -> "Due today"
                                        else -> "$days day(s) remaining until due date"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (days < 0 && !isComplete) Color(0xFFFCA5A5) else Color.White.copy(alpha = 0.8f),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            // ── Direction ──
            Text("Who Owes Whom?", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(
                    selected = direction == "OWES_ME",
                    onClick = { direction = "OWES_ME" },
                    label = { Text("They Owe Me") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = direction == "I_OWE",
                    onClick = { direction = "I_OWE" },
                    label = { Text("I Owe Them") },
                    modifier = Modifier.weight(1f)
                )
            }

            // ── Agreed Amount & Cash Repaid ──
            OutlinedTextField(
                value = agreedAmountText,
                onValueChange = { agreedAmountText = it.filter { c -> c.isDigit() || c == '.' } },
                label = { Text("Total Agreed Repayment Amount (KES) *") },
                placeholder = { Text("e.g. 95000") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )

            OutlinedTextField(
                value = manualPaidText,
                onValueChange = { manualPaidText = it.filter { c -> c.isDigit() || c == '.' } },
                label = { Text("Manual / Cash Repaid Outside SMS (KES)") },
                placeholder = { Text("0") },
                supportingText = { Text("SMS payments received/sent on or after the agreement date are added automatically.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )

            // ── Dates ──
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { datePickerTarget = "AGREEMENT" },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text("Agreement Date", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        Text(dateFmt.format(Date(agreementDate)), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedButton(
                    onClick = { datePickerTarget = "DUE" },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Default.Event, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text("Due Date (Optional)", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        Text(dueDate?.let { dateFmt.format(Date(it)) } ?: "Not set", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // ── Schedule & Optional Installment ──
            Text("Repayment Schedule", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(frequencies) { freq ->
                    FilterChip(
                        selected = frequency == freq,
                        onClick = { frequency = freq },
                        label = { Text(freq) },
                        shape = RoundedCornerShape(18.dp)
                    )
                }
            }

            OutlinedTextField(
                value = installmentText,
                onValueChange = { installmentText = it.filter { c -> c.isDigit() || c == '.' } },
                label = { Text("Agreed Installment Amount (KES, optional)") },
                placeholder = { Text("e.g. 10000") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )

            // ── Terms / Notes ──
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Agreement Details & Notes") },
                placeholder = { Text("e.g. Initial KES 80,000 lost; agreed to repay KES 95,000 total...") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )

            // ── Evidence Vault (Optional Photos & Documents) ──
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Evidence & Documents (Optional)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "Attach signed notes, screenshots, or PDFs — stored privately on-device.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.Gray
                            )
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                val file = createEvidenceImageFile(context)
                                pendingCameraFile = file
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
                                takePictureLauncher.launch(uri)
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Take Photo")
                        }
                        OutlinedButton(
                            onClick = {
                                pickDocLauncher.launch(arrayOf("image/*", "application/pdf", "*/*"))
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Upload File")
                        }
                    }

                    if (evidenceList.isEmpty()) {
                        Text(
                            "No evidence attached — totally fine, you can save without any attachment.",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.Gray
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            evidenceList.forEach { path ->
                                val file = File(path)
                                val isImage = path.lowercase().let {
                                    it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".png") || it.endsWith(".webp")
                                }
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            if (isImage) {
                                                previewImagePath = path
                                            } else {
                                                openLocalEvidenceFile(context, file)
                                            }
                                        },
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (isImage && file.exists()) {
                                            AsyncImage(
                                                model = file,
                                                contentDescription = file.name,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(8.dp)),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                file.name,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                if (isImage) "Tap to preview photo" else "Tap to open document",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color.Gray
                                            )
                                        }
                                        IconButton(onClick = {
                                            evidenceList = evidenceList.filterNot { it == path }
                                        }) {
                                            Icon(Icons.Default.Close, contentDescription = "Remove", tint = Color(0xFFEF4444), modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── Save Button ──
            Button(
                onClick = {
                    val agreed = agreedAmountText.toDoubleOrNull() ?: 0.0
                    if (agreed > 0.0) {
                        viewModel.saveRepaymentPlan(draftPlan.copy(agreedAmount = agreed))
                        onNavigateBack()
                    }
                },
                enabled = (agreedAmountText.toDoubleOrNull() ?: 0.0) > 0.0,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Default.Save, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Save Repayment Agreement", fontWeight = FontWeight.Bold)
            }

            Spacer(Modifier.height(40.dp))
        }
    }
}

private fun getEvidenceDir(context: Context): File {
    val dir = File(context.filesDir, "evidence")
    if (!dir.exists()) dir.mkdirs()
    return dir
}

private fun createEvidenceImageFile(context: Context): File {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    return File(getEvidenceDir(context), "EVIDENCE_${stamp}.jpg")
}

private fun copyUriToEvidenceDir(context: Context, uri: Uri): File? {
    return try {
        var displayName = "evidence_${System.currentTimeMillis()}"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && cursor.moveToFirst()) {
                cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
            }
        }
        val safeName = "${System.currentTimeMillis()}_${displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")}"
        val dest = File(getEvidenceDir(context), safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        }
        if (dest.exists() && dest.length() > 0L) dest else null
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }
}

private fun openLocalEvidenceFile(context: Context, file: File) {
    try {
        val ext = file.name.substringAfterLast(".", "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open evidence"))
    } catch (_: Exception) { }
}
