/** What opens in place of Settings when the plugin couldn't start. Only plain parts: nothing here may need the rest. */
import React, { useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { PluginManager } from 'sn-plugin-lib';
import { saveLogFile } from './startlog';

export default function Problem(): React.JSX.Element {
  const [said, setSaid] = useState('');
  return (
    <View style={styles.root}>
      <Text style={styles.title}>Multitool couldn't start</Text>
      <Text style={styles.text}>
        Something in it doesn't work on this tablet. Create a debug log file and send it to the person who makes Multitool.{'\n\n'}
        • In it: tablet model, system version, error messages, and what Multitool did and when.{'\n'}
        • Not in it: your writing, file names, passwords, accounts or the names of other apps.{'\n'}
        • It shows when you used the tablet, and an error message could hold something unexpected. It's plain text, so read it
        before you share it.{'\n'}
        • Where: the EXPORT folder. Get it by USB or by syncing EXPORT, then upload it.
      </Text>
      <View style={styles.row}>
        <Pressable
          style={styles.button}
          onPress={async () => {
            setSaid('Working on it…');
            setSaid(await saveLogFile(''));
          }}>
          <Text style={styles.buttonText}>Create debug log file</Text>
        </Pressable>
        <Pressable style={styles.button} onPress={() => PluginManager.closePluginView()}>
          <Text style={styles.buttonText}>Close</Text>
        </Pressable>
      </View>
      <Text style={styles.text}>{said}</Text>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#fff', padding: 40 },
  title: { fontSize: 28, fontWeight: 'bold', color: '#000' },
  text: { fontSize: 20, lineHeight: 28, color: '#000', marginTop: 20 },
  row: { flexDirection: 'row', marginTop: 28 },
  button: { borderWidth: 2, borderColor: '#000', borderRadius: 8, paddingHorizontal: 24, paddingVertical: 14, marginRight: 20 },
  buttonText: { fontSize: 20, color: '#000' },
});
