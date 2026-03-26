/**
 * Kindle Writer → Google Docs save endpoint.
 *
 * Setup:
 * 1. Go to https://script.google.com
 * 2. Create a new project, paste this code
 * 3. Click Deploy → New Deployment → Web App
 *    - Execute as: Me
 *    - Who has access: Anyone
 * 4. Copy the deployment URL
 * 5. Enter it in the Kindle Writer app settings as "Google Script URL"
 *
 * Each save creates or updates a Google Doc in your Drive.
 */

function doPost(e) {
  try {
    var data = JSON.parse(e.postData.contents);
    var title = data.title || "Kindle Writer";
    var text = data.text || "";

    // Search for existing doc with this title
    var files = DriveApp.getFilesByName(title);
    var doc;

    if (files.hasNext()) {
      // Update existing doc
      doc = DocumentApp.openById(files.next().getId());
      doc.getBody().clear();
    } else {
      // Create new doc
      doc = DocumentApp.create(title);
    }

    // Write the text
    var body = doc.getBody();
    var paragraphs = text.split('\n');
    for (var i = 0; i < paragraphs.length; i++) {
      if (i === 0) {
        body.getParagraphs()[0].setText(paragraphs[i]);
      } else {
        body.appendParagraph(paragraphs[i]);
      }
    }

    doc.saveAndClose();

    return ContentService.createTextOutput(JSON.stringify({
      ok: true,
      url: doc.getUrl(),
      id: doc.getId()
    })).setMimeType(ContentService.MimeType.JSON);

  } catch (err) {
    return ContentService.createTextOutput(JSON.stringify({
      ok: false,
      error: err.toString()
    })).setMimeType(ContentService.MimeType.JSON);
  }
}
