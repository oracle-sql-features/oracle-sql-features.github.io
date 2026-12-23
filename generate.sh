#!/bin/bash

echo "🔄 Generating navigation"
java .github/scripts/generate_navigation.java "$(pwd)"

echo ""
echo "📦 Installing dependencies"
echo "Please wait..."
npm install

echo ""
echo "📋 Copying syntax highlighting files"
mkdir -p supplemental_ui/js/vendor || exit 1

prism_components=node_modules/prismjs/components
cat "$prism_components/prism-core.min.js" \
    "$prism_components/prism-markup.min.js" \
    "$prism_components/prism-clike.min.js" \
    "$prism_components/prism-javascript.min.js" \
    "$prism_components/prism-sql.min.js" \
    "$prism_components/prism-json.min.js" \
    > supplemental_ui/js/vendor/prism.js || exit 1
cp node_modules/prismjs/themes/prism.css supplemental_ui/css/prism.css || exit 1

echo ""
echo "🛠️  Building site"
echo "Please wait..."
npx antora local-playbook.yml
