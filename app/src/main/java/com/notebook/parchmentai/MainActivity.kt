package com.notebook.parchmentai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import com.notebook.parchmentai.ui.ParchmentNotebookScreen
import com.notebook.parchmentai.viewmodel.ParchmentViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: ParchmentViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ParchmentNotebookScreen(viewModel = viewModel)
        }
    }
}
